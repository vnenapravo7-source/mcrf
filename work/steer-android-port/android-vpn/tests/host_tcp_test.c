/* No NIC or VPN privileges. Exchange full IP packets with the actual pump
 * and run the upstream SOCKS5 dialer against a private stream peer. */
#include "host_tun.h"
#include "hostdial.h"
#include "pxdial.h"
#include <arpa/inet.h>
#include <assert.h>
#include <poll.h>
#include <pthread.h>
#include <stdio.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>

static struct host_tun vpn;
static int tun[2], udp[2];
static atomic_int opened, closed, refuse;
static int filter(void *ctx, const struct flow_key *k, int datagram) {
    (void)ctx;
    assert(!datagram && k->proto==6);
    return k->dport!=443;
}
static unsigned char data[TUN_MSS];
static struct px_node node = {.socks_ver=5, .vn={.host="192.0.2.7",.port=1080}};
static struct host_router router;
static int route(void *ctx, const struct flow_key *key, struct flow_key *target) {
    (void)ctx;
    assert(key->sport==40000 && key->dport==443 && key->proto==6);
    *target=*key;
    if (key->v6) target->dst6[15]=42;
    else target->dst=htonl(0xc000022a);
    return 1;
}
static int allow_v6(void *ctx,const uint8_t ip[16],uint8_t dst[16]) {
    (void)ctx;(void)ip;(void)dst;
    assert(0 && "owner routing must not fall back");
    return 3;
}
static void read_exact(int fd,unsigned char *p,size_t n) {
    while (n) {
        ssize_t got=read(fd,p,n);
        assert(got>0);
        p+=got; n-=got;
    }
}
static void *peer(void *arg) {
    int fd=(int)(intptr_t)arg;
    unsigned char buf[TUN_MSS];
    const unsigned char greeting[]={5,1,0}, method[]={5,0};
    const unsigned char accepted[]={5,0,0,1,0,0,0,0,0,0};
    read_exact(fd,buf,3);
    assert(!memcmp(buf,greeting,3));
    assert(write(fd,method,2)==2);
    read_exact(fd,buf,4);
    assert(buf[0]==5 && buf[1]==1 && !buf[2] && (buf[3]==1 || buf[3]==4));
    unsigned addr=buf[3]==1?4:16;
    read_exact(fd,buf,addr+2);
    assert(buf[addr-1]==42 && buf[addr]==1 && buf[addr+1]==187);
    if (refuse) {
        const unsigned char rejected[]={5,5,0,1,0,0,0,0,0,0};
        assert(write(fd,rejected,10)==10);
        close(fd);
        atomic_fetch_add(&closed,1);
        return NULL;
    }
    assert(write(fd,accepted,10)==10);
    size_t n=addr==4?TUN_MSS:1440;
    read_exact(fd,buf,n);
    assert(!memcmp(buf,data,n));
    assert(write(fd,buf,n)==(ssize_t)n);
    /* Any duplicate sent by the TCP endpoint would reach the wire here. */
    if (addr==4) assert(read(fd,buf,1)==0);
    close(fd);
    atomic_fetch_add(&closed,1);
    return NULL;
}
/* trdial.c has a built-in test transport. Only the physical socket changes. */
int hsdl_test_dial(const char *host,uint16_t port,int timeout) {
    assert(!strcmp(host,node.vn.host) && port==1080 && timeout>0);
    int pair[2];assert(!socketpair(AF_UNIX,SOCK_STREAM,0,pair));
    pthread_t tid;assert(!pthread_create(&tid,NULL,peer,(void *)(intptr_t)pair[1]));
    pthread_detach(tid);
    atomic_fetch_add(&opened,1);
    return pair[0];
}
static void *pump(void *arg) {
    (void)arg;
    host_tun_pump(&vpn,tun[1],udp[1]);
    return NULL;
}
static void inject(int v6,int port,int flags,uint32_t seq,uint32_t ack,size_t n) {
    unsigned char pkt[TUN_MTU],src[16]={0xfd,1},dst[16]={0xfd,2};
    unsigned mss=(flags&TCP_SYN)?TUN_MSS:0;
    size_t len=v6?tcp_build6(pkt,sizeof(pkt),src,dst,40000,port,seq,ack,flags,data,n,8192,mss,-1)
        :tcp_build(pkt,sizeof(pkt),htonl(0x0a590002),htonl(0xc0000201),40000,port,seq,ack,
                   flags,data,n,8192,mss,-1);
    assert(len && write(tun[0],pkt,len)==(ssize_t)len);
}
static ssize_t packet(int fd,unsigned char *pkt) {
    struct pollfd p={fd,POLLIN,0};assert(poll(&p,1,2000)==1);
    ssize_t n=read(fd,pkt,TUN_MTU);assert(n>0);return n;
}
static struct flow_key expect(int v6,int flags,size_t len) {
    unsigned char pkt[TUN_MTU];struct flow_key k={0};size_t off;
    ssize_t n=packet(tun[0],pkt);
    assert(!ip_parse(pkt,n,&k,&off));
    assert(k.v6==v6 && k.dport==40000 && k.tcp_flags==flags);
    assert(n==(ssize_t)(off+len) && !memcmp(pkt+off,data,len));
    return k;
}
static void exchange(int v6) {
    uint32_t seq=UINT32_MAX-10;
    inject(v6,80,TCP_SYN,seq,0,0);
    assert(expect(v6,TCP_RST|TCP_ACK,0).ack==seq+1);
    assert(atomic_load(&opened)==v6);
    inject(v6,443,TCP_SYN,seq,0,0);
    struct flow_key syn=expect(v6,TCP_SYN|TCP_ACK,0);
    inject(v6,443,TCP_SYN,seq,0,0);
    assert(expect(v6,TCP_SYN|TCP_ACK,0).seq==syn.seq);
    uint32_t ack=syn.seq+1;
    ++seq;
    inject(v6,443,TCP_ACK,seq,ack,0);
    size_t len=v6?1440:TUN_MSS;
    /* Simulate a retransmission overlapping a prefix accepted earlier. */
    inject(v6,443,TCP_ACK,seq,ack,50);
    assert(expect(v6,TCP_ACK,0).ack==seq+50);
    inject(v6,443,TCP_ACK|TCP_PSH,seq,ack,len);
    assert(expect(v6,TCP_ACK,0).ack==(uint32_t)(seq+len));
    assert(expect(v6,TCP_ACK|TCP_PSH,len).seq==ack);
    /* Withhold ACK once, then duplicate the upload. Neither may be
     * delivered twice to the dialer or counted twice. */
    assert(expect(v6,TCP_ACK|TCP_PSH,len).seq==ack);
    inject(v6,443,TCP_ACK,seq,ack,len);
    seq+=len;ack+=len;
    assert(expect(v6,TCP_ACK,0).ack==seq);
    inject(v6,443,TCP_ACK|TCP_FIN,seq,ack,0);
    assert(expect(v6,TCP_ACK,0).ack==seq+1);
    if (v6) {
        struct flow_key fin=expect(v6,TCP_ACK|TCP_FIN,0);
        assert(fin.seq==ack && fin.ack==seq+1);
        inject(v6,443,TCP_ACK,seq+1,ack+1,0);
    } else inject(v6,443,TCP_RST,seq+1,ack,0);
}
int main(void) {
    router.inner=(struct dialer){.ops=&proxy_socks_dialer,.ctx=&node};
    router.route_owned=route;router.route6=allow_v6;
    vpn.dialer=(struct dialer){.ops=&host_dialer,.ctx=&router};
    vpn.filter=filter;
    memset(data,0x53,sizeof(data));
    assert(!socketpair(AF_UNIX,SOCK_DGRAM,0,tun));
    assert(!socketpair(AF_UNIX,SOCK_DGRAM|SOCK_NONBLOCK,0,udp));
    pthread_t tid;assert(!pthread_create(&tid,NULL,pump,NULL));
    exchange(0);exchange(1);
    assert(vpn.blocked==2 && vpn.tx==2900 && vpn.rx==2900);
    unsigned char pkt[TUN_MTU];
    struct tun_dev dev={.fd=tun[0]};
    udp_write_to_client(&dev,htonl(1),htonl(2),39800,53,data,12,1);
    assert(packet(udp[0],pkt)==40 && pkt[9]==17);
    assert(write(udp[0],pkt,40)==40 && packet(tun[0],pkt)==40);
    refuse=1;
    inject(0,443,TCP_SYN,30,0,0);
    assert(expect(0,TCP_RST|TCP_ACK,0).ack==31);
    atomic_store(&vpn.stop,1);assert(!pthread_join(tid,NULL));
    for(int i=0;i<100 && closed<3;i++)usleep(10000);
    assert(opened==3 && closed==3 && vpn.tx==2912 && vpn.rx==2912);
    for(int i=0;i<2;++i){close(tun[i]);close(udp[i]);}
    puts("PASS: IPv4/IPv6 SYN, policy RST, SOCKS5 CONNECT/refusal, overlapping segments and full MSS echo, retry, wraparound, FIN, UDP separation");
    return 0;
}
