/* Exercise unmodified stack_run_fd behind host_stack. A rejected flow returns
 * ICMP. An allowed one uses the host router with an anonymous exit socket. */
#include "hostdial.h"
#include "host_tun.h"
#include <arpa/inet.h>
#include <assert.h>
#include <poll.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>

static struct host_tun vpn;
static int pair[2];
static int exit_pair[2];
int tr_dial(const char *host, uint16_t port, int timeout) {
    (void)host; (void)port; (void)timeout;
    assert(0);
    return -1;
}
int tr_dial_udp(const char *host, uint16_t port) {
    assert(!strcmp(host,"192.0.2.42") && port==443);
    return exit_pair[1]; /* transferred to the worker */
}
static uint64_t route(void *ctx, uint32_t ip) {
    (void)ctx;
    assert(ip==0x01010101);
    return (2ULL << 32) | 0xc000022a;
}
static struct host_router router={.route=route};
static int policy(void *arg, const struct flow_key *k, int udp) {
    assert(arg==&vpn && udp && k->proto==17 && k->sport==40000);
    return k->dport==443 ? host_route_filter(&router,k,udp) : -1;
}
static void *run(void *arg) {
    (void)arg;
    host_tun_run(&vpn,pair[1]);
    return NULL;
}
int main(void) {
    setenv("STEER_TUN_THREADS","2",1);
    setenv("STEER_TUN_CONNECTORS","1",1);
    vpn.filter=policy;vpn.context=&vpn;
    vpn.dialer=(struct dialer){.ops=&host_dialer,.ctx=&router};
    assert(!socketpair(AF_UNIX,SOCK_DGRAM,0,exit_pair));
    assert(!socketpair(AF_UNIX,SOCK_DGRAM,0,pair));
    pthread_t tid;assert(!pthread_create(&tid,NULL,run,NULL));
    struct tun_dev tun={.fd=pair[0]};
    unsigned char buf[1500]={0};
    udp_write_to_client(&tun,htonl(0x0a590002),htonl(0x01010101),40000,53,buf,12,1);
    struct pollfd p={pair[0],POLLIN,0};assert(poll(&p,1,5000)==1);
    assert(read(pair[0],buf,sizeof(buf))>=56 && buf[9]==1 && buf[20]==3 && buf[21]==3);
    const unsigned char message[]="udp request";
    udp_write_to_client(&tun,htonl(0x0a590002),htonl(0x01010101),40000,443,message,sizeof(message),1);
    struct pollfd out={exit_pair[0],POLLIN,0};assert(poll(&out,1,5000)==1);
    assert(read(exit_pair[0],buf,sizeof(buf))==sizeof(message) && !memcmp(buf,message,sizeof(message)));
    assert(write(exit_pair[0],"reply",5)==5);
    assert(poll(&p,1,5000)==1);
    ssize_t n=read(pair[0],buf,sizeof(buf));
    struct flow_key k={0};size_t off;
    assert(n==33 && !ip_parse(buf,n,&k,&off) && k.proto==17);
    assert(k.src==htonl(0x01010101) && k.sport==443 && k.dport==40000 && off==28);
    assert(!memcmp(buf+off,"reply",5));
    atomic_store(&vpn.stop,1);
    assert(!pthread_join(tid,NULL));
    assert(vpn.blocked==1 && vpn.tx==12+sizeof(message) && vpn.rx==5);
    close(exit_pair[0]);close(pair[0]);close(pair[1]);
    puts("PASS: UDP packet -> upstream stack_run_fd -> ICMP rejection and routed UDP echo");
    return 0;
}
