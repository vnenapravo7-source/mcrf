#include "hostdial.h"
#include "transport.h"
#include <arpa/inet.h>
#include <errno.h>
#include <stdlib.h>
#include <string.h>
#include <stdio.h>
#include <sys/socket.h>
#include <sys/epoll.h>
#include <sys/time.h>
#include <unistd.h>

struct session {
    struct host_router *router;
    void *inner;
    struct flow_key key;
    struct flow_key original;
    int direct, local, udp, fd,notified;
    struct session *connecting_next;
    uint64_t deadline;
    unsigned char *pending;
    size_t pending_n;
    int failed;
    /* stack_sess_* locates the owning slot from the session pointer.
     * Keep protocol state inside that slot, including for DC_INLOOP. */
    _Alignas(max_align_t) unsigned char storage[];
};
static void notify_result(struct session *s,int ready){
    if(s->notified||!s->router||!s->router->flow_result||s->udp||s->local)return;
    s->notified=1;s->router->flow_result(s->router->host,&s->original,ready);
}
int host_route_filter(void *ctx,const struct flow_key *key,int udp){
    (void)udp;const struct host_router *r=ctx;
    if(key->v6){
        if(!r->route6)return -1; /* owned callback cannot enable IPv6 capture */
        if(key->dport==53)return 0;
        if(r->route_owned)return 0; /* owner checked once in flow_open, before any dial */
        uint8_t target[16];int action=r->route6?r->route6(r->host,key->dst6,target):3;
        return action==1||action==2?0:-1;
    }
    if(key->dport==53||(!r->route_port&&ntohl(key->dst)==0x0a590003u&&key->dport==5353))return 0;
    if(r->route_owned)return 0;
    unsigned action=(r->route_port?r->route_port(r->host,ntohl(key->dst),key->dport,key->proto):r->route(r->host,ntohl(key->dst)))>>32;
    return action==1||action==2||(r->route_port&&(ntohl(key->dst)&0xfffffc00u)==0x0a590400u&&key->dport==5353&&(action==4||action==5))?0:-1;
}
static const char *peer(const void *ctx){(void)ctx;return "android-host-router";}
static void describe(const void *ctx,char *out,size_t n){(void)ctx;snprintf(out,n,"Android DNS/domain routing");}
static const char *error_text(int rc){(void)rc;return "Host route or connection rejected";}
static void clear(void *p){struct session *s=p;*s=(struct session){.fd=-1};}
static void unqueue(struct session *s);
static void close_session(void *p){
    struct session *s=p;
    notify_result(s,0);
    if(s->inner){s->router->inner.ops->close(s->inner);s->inner=NULL;}
    if(s->deadline)unqueue(s);
    free(s->pending);s->pending=NULL;
    if(s->fd>=0){close(s->fd);s->fd=-1;}
}
static int open_flow(const void *ctx,void *p,const struct flow_key *key,int udp){
    struct host_router *r=(struct host_router *)ctx;struct session *s=p;
    s->router=r;s->key=s->original=*key;s->udp=udp;s->direct=0;s->local=0;s->notified=0;
    if(key->v6&&!r->route6)return -1;
    if(!r->route){ /* Unmanaged VPN keeps the original numeric target. */ }
    else if(key->v6&&key->dport==53&&r->route6){
        s->direct=s->local=1;s->key.v6=0;s->key.dst=htonl(INADDR_LOOPBACK);s->key.dport=r->dns_port;
    }
    else if(!key->v6&&key->dport==53){s->direct=s->local=1;s->key.dst=htonl(INADDR_LOOPBACK);s->key.dport=r->dns_port;}
    else if(!key->v6&&!r->route_port&&ntohl(key->dst)==0x0a590003u && key->dport==5353){s->key.dst=r->upstream_dns;s->key.dport=53;}
    else if(r->route_owned){
        int action=r->route_owned(r->host,key,&s->key);
        if((action==4||action==5)&&r->route_port&&host_dns_control_rewrite(key)){action-=3;s->key.dport=53;}
        if(action!=1&&action!=2){atomic_fetch_add(&r->blocked,1);return -1;}
        s->direct=action==2;
    }
    else if(key->v6){
        int action=r->route6?r->route6(r->host,key->dst6,s->key.dst6):3;
        if(action!=1&&action!=2){atomic_fetch_add(&r->blocked,1);return -1;}
        s->direct=action==2;
    }
    else {
        uint64_t route=r->route_port?r->route_port(r->host,ntohl(key->dst),key->dport,key->proto):r->route(r->host,ntohl(key->dst));unsigned action=route>>32;
        if(r->route_port&&(action==4||action==5)){
            if(key->dport!=5353||(ntohl(key->dst)&0xfffffc00u)!=0x0a590400u)return -1;
            action-=3;s->key.dport=53;
        }
        if(action!=1&&action!=2){atomic_fetch_add(&r->blocked,1);return -1;}
        s->key.dst=htonl((uint32_t)route);s->direct=action==2;
    }
    if(!s->direct){
        if(udp&&!r->inner.ops->dgram_frame)return -1;
        s->inner=s->storage;
        r->inner.ops->clear(s->inner);
        if(r->inner.ops->flow_open(r->inner.ctx,s->inner,&s->key,udp)!=0){close_session(s);return -1;}
    }
    return 0;
}
static int loop_connect(struct session *s,int timeout);
static int connect_session(const void *ctx,void *p,int timeout){
    (void)ctx;struct session *s=p;
    if(!s->direct){int rc=s->router->inner.ops->connect(s->router->inner.ctx,s->inner,timeout);if(rc)notify_result(s,0);return rc;}
    if(s->router->inner.ops && (s->router->inner.ops->caps & DC_INLOOP))return loop_connect(s,timeout);
    char ip[INET6_ADDRSTRLEN];struct in_addr addr={s->key.dst};
    if(!inet_ntop(s->key.v6?AF_INET6:AF_INET,flow_dst_bytes(&s->key),ip,sizeof(ip)))return -1;
    if(!s->local){s->fd=s->udp?tr_dial_udp(ip,s->key.dport):tr_dial(ip,s->key.dport,timeout);notify_result(s,s->fd>=0);return s->fd<0?-1:0;}
    /* Only our private loopback DNS listener bypasses socket protection. */
    int fd=socket(AF_INET,(s->udp?SOCK_DGRAM:SOCK_STREAM)|SOCK_CLOEXEC,0);if(fd<0)return -1;
    struct timeval tv={.tv_sec=timeout};setsockopt(fd,SOL_SOCKET,SO_SNDTIMEO,&tv,sizeof(tv));
    struct sockaddr_in sa={.sin_family=AF_INET,.sin_port=htons(s->key.dport),.sin_addr=addr};
    if(connect(fd,(struct sockaddr *)&sa,sizeof(sa))){close(fd);return -1;}
    s->fd=fd;return 0;
}
static int fd_of(const void *p){const struct session *s=p;return s->direct?s->fd:(s->inner?s->router->inner.ops->fd(s->inner):-1);}
static int has_data(const void *p){const struct session *s=p;return !s->direct&&s->inner&&s->router->inner.ops->has_data&&s->router->inner.ops->has_data(s->inner);}
static int aux_fd(const void *p){const struct session *s=p;return !s->direct&&s->inner&&s->router->inner.ops->aux_fd?s->router->inner.ops->aux_fd(s->inner):-1;}
static int aux_drain(void *p){struct session *s=p;return !s->direct&&s->inner&&s->router->inner.ops->aux_drain?s->router->inner.ops->aux_drain(s->inner):-1;}
static size_t aux_pending(const void *p){
    const struct session *s=p;
    return !s->direct&&s->inner&&s->router->inner.ops->aux_pending?s->router->inner.ops->aux_pending(s->inner):0;
}
static long room(const void *ctx,void *p){(void)ctx;struct session *s=p;if(s->pending_n)return 0;return !s->direct&&s->router->inner.ops->room?s->router->inner.ops->room(s->router->inner.ctx,s->inner):-1;}
static int send_one(struct session *s,const unsigned char *d,size_t n){
    if(!s->direct){
        const struct dialer *inner=&s->router->inner;
        static __thread unsigned char framed[UDP_DGRAM_ABS+128];
        if(s->udp){n=inner->ops->dgram_frame(d,n,framed,sizeof(framed));if(!n)return SEND_FATAL;d=framed;}
        int rc=inner->ops->send(inner->ctx,s->inner,&s->key,s->udp,d,n);
        /* send(0) submits the protocol request for server-first TCP. */
        if(rc==SEND_OK)notify_result(s,1);else if(rc==SEND_FATAL)notify_result(s,0);
        return rc;
    }
    if(!n&&!s->udp)return SEND_OK;
    if(s->udp){ssize_t w=send(s->fd,d,n,MSG_DONTWAIT|MSG_NOSIGNAL);return w==(ssize_t)n?SEND_OK:(w<0&&(errno==EAGAIN||errno==EWOULDBLOCK||errno==EINTR)?SEND_AGAIN:SEND_FATAL);}
    if(s->router->inner.ops->caps & DC_INLOOP){
        if(s->pending_n)return SEND_AGAIN;
        ssize_t sent;
        do {sent=send(s->fd,d,n,MSG_NOSIGNAL);} while(sent<0&&errno==EINTR);
        if(sent<0)return errno==EAGAIN?SEND_AGAIN:SEND_FATAL;
        if((size_t)sent<n){
            s->pending_n=n-sent;
            s->pending=malloc(s->pending_n);
            if(!s->pending)return SEND_FATAL;
            memcpy(s->pending,d+sent,s->pending_n);
        }
        return SEND_OK;
    }
    size_t at=0;while(at<n){ssize_t w=send(s->fd,d+at,n-at,MSG_NOSIGNAL);if(w<0&&errno==EINTR)continue;if(w<=0)return SEND_FATAL;at+=(size_t)w;}return SEND_OK;
}
static int send_counted(struct session *s,const unsigned char *data,size_t n){
    int rc=send_one(s,data,n);
    if(rc==SEND_OK)atomic_fetch_add(&s->router->tx,n);
    return rc;
}
static int send_data(const void *ctx,void *p,const struct flow_key *key,int udp,const unsigned char *d,size_t n){
    (void)ctx;(void)key;struct session *s=p;if(!udp)return send_counted(s,d,n);
    size_t at=0;while(at<n){if(n-at<2)return SEND_FATAL;size_t len=((size_t)d[at]<<8)|d[at+1];if(len>n-at-2)return SEND_FATAL;
        int rc=send_counted(s,d+at+2,len);if(rc!=SEND_OK)return at?SEND_FATAL:rc;at+=len+2;}
    return SEND_OK;
}
static size_t frame(const unsigned char *p,size_t n,unsigned char *out,size_t cap){if(n+2>cap||n>65535)return 0;out[0]=n>>8;out[1]=n;memcpy(out+2,p,n);return n+2;}
static int read_data(void *p,unsigned char *buf,size_t cap,const unsigned char **data,size_t *got){
    struct session *s=p;if(!s->direct)return s->router->inner.ops->read(s->inner,buf,cap,data,got);
    if(s->failed)return -1;
    static __thread unsigned char big[UDP_DGRAM_ABS];if(s->udp){buf=big;cap=sizeof(big);}*data=buf;*got=0;
    ssize_t n=recv(s->fd,buf,cap,MSG_DONTWAIT|(s->udp?MSG_TRUNC:0));
    if(n>0){if((size_t)n>cap)return -1;*got=n;return 0;}
    if(n==0&&s->udp)return 0; /* upstream ignores empty datagrams */
    if(n<0&&(errno==EAGAIN||errno==EWOULDBLOCK||errno==EINTR))return 0;
    if(n<0)s->failed=1;
    return -1;
}
struct counted_emit {struct host_router *router;dialer_emit_fn emit;void *arg;};
static int emit_payload(void *arg,const unsigned char *data,size_t n){
    struct counted_emit *e=arg;
    int rc=e->emit(e->arg,data,n);
    if(!rc)atomic_fetch_add(&e->router->rx,n);
    return rc;
}
static int deliver(const void *ctx,void *p,int udp,const unsigned char *d,size_t n,dialer_emit_fn emit,void *arg){
    (void)ctx;struct session *s=p;struct counted_emit e={s->router,emit,arg};
    return s->direct?emit_payload(&e,d,n):s->router->inner.ops->deliver(s->router->inner.ctx,s->inner,udp,d,n,emit_payload,&e);
}
static int stale(const void *ctx,const void *session){
    (void)session;
    return atomic_load(&((const struct host_router *)ctx)->stop);
}
static const struct dialer_ops host_dialer={.name="android-router",.sess_size=sizeof(struct session),
    .peer=peer,.describe=describe,.strerror=error_text,.connect=connect_session,.close=close_session,.clear=clear,.fd=fd_of,
    .has_data=has_data,.aux_fd=aux_fd,.aux_drain=aux_drain,.aux_pending=aux_pending,.flow_open=open_flow,.send=send_data,.room=room,
    .stale=stale,.dgram_frame=frame,.dgram_max=UDP_DGRAM_MAX,.read=read_data,.deliver=deliver};

/* DC_INLOOP applies to the whole stack. QUIC runs on the worker, while
 * local DNS and direct connections need their own readiness notifications.
 * Each worker watches one nested epoll fd through Steer's loop API. */
static const struct dialer_ops *loop_ops;
static __thread int direct_ep=-1;
static __thread struct session *connecting;

static void loop_start(int worker,int workers){
    loop_ops->loop_start(worker,workers);
    direct_ep=epoll_create1(EPOLL_CLOEXEC);
    if(direct_ep>=0 && stack_loop_watch(direct_ep)){
        close(direct_ep);
        direct_ep=-1;
    }
}
static void loop_stop(void){
    if(direct_ep>=0)close(direct_ep);
    direct_ep=-1;
    loop_ops->loop_stop();
}
static void unqueue(struct session *s){
    struct session **link=&connecting;
    while(*link && *link!=s)link=&(*link)->connecting_next;
    if(*link)*link=s->connecting_next;
    s->deadline=0;
}
static int loop_connect(struct session *s,int timeout){
    if(direct_ep<0)return -1;
    int family=s->key.v6?AF_INET6:AF_INET;
    s->fd=socket(family,(s->udp?SOCK_DGRAM:SOCK_STREAM)|SOCK_CLOEXEC|SOCK_NONBLOCK,0);
    if(s->fd<0)return -1;
    if(!s->local && (!s->router->protect || s->router->protect(s->router->host,s->fd)))return -1;
    struct sockaddr_in v4={.sin_family=AF_INET,.sin_port=htons(s->key.dport),.sin_addr={s->key.dst}};
    struct sockaddr_in6 v6={.sin6_family=AF_INET6,.sin6_port=htons(s->key.dport)};
    memcpy(&v6.sin6_addr,s->key.dst6,16);
    int rc=connect(s->fd,s->key.v6?(struct sockaddr *)&v6:(struct sockaddr *)&v4,
                   s->key.v6?sizeof(v6):sizeof(v4));
    if(rc && errno!=EINPROGRESS)return -1;
    struct epoll_event event={.events=EPOLLIN|EPOLLOUT|EPOLLET,.data.ptr=s};
    if(epoll_ctl(direct_ep,EPOLL_CTL_ADD,s->fd,&event))return -1;
    if(rc){
        s->deadline=stack_now_ns()+(uint64_t)timeout*1000000000;
        s->connecting_next=connecting;
        connecting=s;
    }else{
        notify_result(s,1);
        stack_sess_ready(s,0);
    }
    return 0;
}
static int loop_wait(void){
    int wait=loop_ops->loop_wait();
    uint64_t now=stack_now_ns();
    for(struct session *s=connecting;s;s=s->connecting_next){
        int ms=s->deadline<=now?0:(int)((s->deadline-now+999999)/1000000);
        if(wait<0 || ms<wait)wait=ms;
    }
    return wait;
}
static void flush_direct(struct session *s){
    while(s->pending_n){
        ssize_t n=send(s->fd,s->pending,s->pending_n,MSG_NOSIGNAL);
        if(n<0 && errno==EINTR)continue;
        if(n<0 && errno==EAGAIN)return;
        if(n<=0){s->failed=1;stack_sess_rx(s);return;}
        s->pending_n-=n;
        if(s->pending_n)memmove(s->pending,s->pending+n,s->pending_n);
        else{free(s->pending);s->pending=NULL;}
    }
    stack_sess_room(s);
}
static void loop_poll(int ready){
    loop_ops->loop_poll(ready);
    if(ready && direct_ep>=0){
        struct epoll_event events[64];
        int n=epoll_wait(direct_ep,events,64,0);
        for(int i=0;i<n;i++){
            struct session *s=events[i].data.ptr;
            if(s->deadline){
                int error=0;
                socklen_t len=sizeof(error);
                int failed=getsockopt(s->fd,SOL_SOCKET,SO_ERROR,&error,&len) || error;
                unqueue(s);
                notify_result(s,!failed);
                stack_sess_ready(s,failed?-1:0);
                if(failed)continue;
            }
            if(events[i].events&EPOLLOUT)flush_direct(s);
            if(events[i].events&(EPOLLIN|EPOLLHUP|EPOLLERR))stack_sess_rx(s);
        }
    }
    for(struct session *s=connecting,*next;s;s=next){
        next=s->connecting_next;
        if(s->deadline<=stack_now_ns()){
            unqueue(s);
            stack_sess_ready(s,-1);
        }
    }
}
static int aborted(const void *p){
    const struct session *s=p;
    return s->direct?s->failed:loop_ops->aborted(s->inner);
}
struct dialer host_routed_dialer(struct host_router *router){
    static struct dialer_ops ops;
    ops=host_dialer;
    ops.sess_size+=router->inner.ops->sess_size;
    if(router->inner.ops->caps & DC_INLOOP){
        loop_ops=router->inner.ops;
        ops.caps=DC_INLOOP;
        ops.loop_start=loop_start;
        ops.loop_wait=loop_wait;
        ops.loop_poll=loop_poll;
        ops.loop_stop=loop_stop;
        ops.aborted=aborted;
    }
    return (struct dialer){.ops=&ops,.ctx=router,.silence_s=router->inner.silence_s};
}
