/* Exercise the Android adapter inside the real stack. The echo dialer uses
 * worker callbacks like QUIC. The local resolver uses a separate socket. */
#include "hostdial.h"
#include "stack.h"
#include <assert.h>
#include <poll.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <sys/socket.h>
#include <unistd.h>

static int tun[2], dns[2];
static atomic_int protected;
static struct host_router router;
static const uint32_t alias=0x0a5a0001, target=0xc000022a;
static uint64_t route(void *ctx,uint32_t ip){
    (void)ctx;
    if(ip==alias+1)return (2ULL<<32)|target;
    assert(ip==alias);
    return (1ULL<<32)|target;
}
int tr_dial(const char *host,uint16_t port,int timeout){
    (void)host;(void)port;(void)timeout;abort();
}
int tr_dial_udp(const char *host,uint16_t port){(void)host;(void)port;abort();}

static int deny_protect(void *ctx,int fd){
    (void)ctx;
    assert(fd>=0);
    atomic_fetch_add(&protected,1);
    return -1;
}

#ifdef STEER_TEST_LOCAL_IO
/* Restricted hosts use a packet pair instead of a loopback listener. */
int __wrap_socket(int family,int type,int proto){
    assert(family==AF_INET && (type&SOCK_DGRAM) && (type&SOCK_NONBLOCK) && !proto);
    return dup(dns[1]);
}
int __wrap_connect(int fd,const struct sockaddr *addr,socklen_t len){
    const struct sockaddr_in *v4=(const struct sockaddr_in *)addr;
    assert(fd>=0 && len==sizeof(*v4) && v4->sin_addr.s_addr==htonl(INADDR_LOOPBACK));
    assert(ntohs(v4->sin_port)==router.dns_port);
    return 0;
}
#endif
struct echo {size_t size;unsigned char data[32];};
static void clear(void *s){memset(s,0,sizeof(struct echo));}
static int open_echo(const void *ctx,void *s,const struct flow_key *k,int udp){
    (void)ctx;(void)s;
    assert(k->dst==htonl(target) && k->dport==443 && k->proto==(udp?17:6));
    return 0;
}
static int connect_echo(const void *ctx,void *s,int timeout){
    (void)ctx;(void)timeout;
    stack_sess_ready(s,0);
    return 0;
}
static int fd(const void *s){(void)s;return -1;}
static size_t frame(const unsigned char *p,size_t n,unsigned char *out,size_t cap){
    assert(n<=cap);memcpy(out,p,n);return n;
}
static int send_echo(const void *ctx,void *s,const struct flow_key *k,int udp,const unsigned char *p,size_t n){
    (void)ctx;(void)udp;
    assert(k->dst==htonl(target));
    if(!n)return SEND_OK;
    struct echo *e=s;
    assert(!e->size && n<=sizeof(e->data));
    e->size=n;
    memcpy(e->data,p,n);
    stack_sess_rx(s);
    return SEND_OK;
}
static int read_echo(void *s,unsigned char *buf,size_t cap,const unsigned char **p,size_t *n){
    struct echo *e=s;
    assert(e->size<=cap);
    *n=e->size;*p=buf;
    memcpy(buf,e->data,*n);e->size=0;
    return 0;
}
static int deliver(const void *ctx,void *s,int udp,const unsigned char *p,size_t n,dialer_emit_fn emit,void *arg){
    (void)ctx;(void)s;(void)udp;
    return emit(arg,p,n);
}
static void start(int w,int n){assert(w==0 && n==1);}
static void step(int ready){(void)ready;}
static void stop(void){}
static int wait_ms(void){return -1;}
static int aborted(const void *s){(void)s;return 0;}
static const struct dialer_ops echo_ops={
    .caps=DC_INLOOP,.sess_size=sizeof(struct echo),.clear=clear,.close=clear,.fd=fd,
    .flow_open=open_echo,.connect=connect_echo,.send=send_echo,.dgram_frame=frame,
    .read=read_echo,.deliver=deliver,.loop_start=start,.loop_poll=step,.loop_wait=wait_ms,
    .loop_stop=stop,.aborted=aborted
};
static void *run(void *arg){
    (void)arg;
    struct tun_out out={.device="test"};
    struct dialer d=host_routed_dialer(&router);
    assert(d.ops->caps&DC_INLOOP);
    stack_set_flow_filter(host_route_filter,&router);
    stack_run_fd(&out,&d,tun[1],NULL,NULL);
    abort();
}
static unsigned char buf[1500];
static ssize_t receive(int fd){
    struct pollfd p={.fd=fd,.events=POLLIN};
    assert(poll(&p,1,3000)==1);
    ssize_t n=read(fd,buf,sizeof(buf));
    assert(n>0);
    return n;
}
static size_t packet(struct flow_key *k){
    ssize_t n=receive(tun[0]);
    size_t off;
    assert(!ip_parse(buf,n,k,&off));
    return n-off;
}
int main(void){
    setenv("STEER_TUN_THREADS","1",1);
    router.inner.ops=&echo_ops;router.route=route;router.protect=deny_protect;
    assert(!socketpair(AF_UNIX,SOCK_DGRAM,0,tun));
#ifdef STEER_TEST_LOCAL_IO
    router.dns_port=15353;
    assert(!socketpair(AF_UNIX,SOCK_DGRAM,0,dns));
#else
    dns[0]=socket(AF_INET,SOCK_DGRAM,0);
    struct sockaddr_in local={.sin_family=AF_INET,.sin_addr={htonl(INADDR_LOOPBACK)}};
    socklen_t address_len=sizeof(local);
    assert(dns[0]>=0 && !bind(dns[0],(struct sockaddr *)&local,address_len));
    assert(!getsockname(dns[0],(struct sockaddr *)&local,&address_len));
    router.dns_port=ntohs(local.sin_port);
#endif
    pthread_t tid;
    assert(!pthread_create(&tid,NULL,run,NULL));
    struct tun_dev dev={.fd=tun[0]};
    uint32_t src=htonl(0x0a590002), dst=htonl(alias);
    const unsigned char message[]="ping";
    struct flow_key k={0};
    udp_write_to_client(&dev,src,dst,41000,443,message,4,1);
    assert(packet(&k)==4 && k.src==dst && k.sport==443 && !memcmp(buf+28,message,4));
    /* Both datagrams go to the same worker. The direct socket must be
     * rejected before connect, the private DNS socket must still work. */
    udp_write_to_client(&dev,src,htonl(alias+1),41003,443,message,4,2);
    udp_write_to_client(&dev,src,htonl(0x0a590001),41001,53,message,4,3);
#ifdef STEER_TEST_LOCAL_IO
    assert(receive(dns[0])==4 && !memcmp(buf,message,4));
    assert(write(dns[0],"pong",4)==4);
#else
    struct pollfd listener={.fd=dns[0],.events=POLLIN};
    assert(poll(&listener,1,3000)==1);
    assert(recvfrom(dns[0],buf,sizeof(buf),0,(struct sockaddr *)&local,&address_len)==4);
    assert(!memcmp(buf,message,4) && local.sin_addr.s_addr==htonl(INADDR_LOOPBACK));
    assert(sendto(dns[0],"pong",4,0,(struct sockaddr *)&local,address_len)==4);
#endif
    assert(protected==1);
    assert(packet(&k)==4 && k.sport==53 && !memcmp(buf+28,"pong",4));
    size_t len=tcp_build_af(buf,sizeof(buf),0,(void *)&src,(void *)&dst,41002,443,100,0,TCP_SYN,NULL,0,32000,1200,-1,NULL);
    assert(len && write(tun[0],buf,len)==(ssize_t)len);
    assert(!packet(&k) && k.src==dst && (k.tcp_flags&TCP_SYN) && k.ack==101);
    len=tcp_build_af(buf,sizeof(buf),0,(void *)&src,(void *)&dst,41002,443,101,k.seq+1,TCP_ACK,message,4,32000,0,-1,NULL);
    assert(len && write(tun[0],buf,len)==(ssize_t)len);
    size_t n;
    do {n=packet(&k);assert(!(k.tcp_flags&TCP_RST));} while(!n);
    assert(n==4 && k.ack==105 && k.src==dst && !memcmp(buf+40,message,4));
    atomic_store(&router.stop,1);
    stack_nodes_changed();
    do {packet(&k);} while(!(k.tcp_flags&TCP_RST));
    assert(router.tx==12 && router.rx==12);
    puts("PASS: DC_INLOOP, TCP/UDP aliases, local DNS, payload counters and stale reset");
    return 0;
}
