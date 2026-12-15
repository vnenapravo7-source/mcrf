/* TCP endpoint for the local VpnService link. The pump alone touches TCP
 * state and the TUN. Each blocking Steer dialer owns a private stream peer.
 * No packet is forwarded to the physical network by this endpoint. */
#include "host_tun.h"
#include "route_relay.h"
#include "rtx.h"
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <sys/random.h>
#include <sys/socket.h>
#include <time.h>
#include <unistd.h>

enum { FLOWS = 128, WINDOW = 32768, RTO = 300, IDLE = 300000 };
struct relay {
    struct host_tun *vpn;
    struct flow_key key;
    int fd;
    atomic_int ready, cancelled, refs;
};
static atomic_int workers;
struct flow {
    struct relay *relay;
    int fd;
    uint32_t recv_next, send_next, window, mss;
    struct rtx outstanding;
    int syn_sent, established, paused, client_fin, remote_eof, sent_fin, fin_acked;
    int64_t last, retry;
    unsigned retries;
};

static int64_t now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}
static void release(struct relay *r) {
    if (atomic_fetch_sub(&r->refs, 1) == 1) free(r);
}
static int cancelled(void *arg) {
    struct relay *r = arg;
    return atomic_load(&r->cancelled) || atomic_load(&r->vpn->stop);
}
static void ready(void *arg, int success) {
    struct relay *r = arg;
    atomic_store(&r->ready, success ? 1 : -1);
}
static void *relay_thread(void *arg) {
    struct relay *r = arg;
    steer_route_relay(&r->vpn->dialer, &r->key, 0, r->fd, 15000, IDLE, ready, cancelled, r);
    release(r);
    atomic_fetch_sub(&workers, 1);
    return NULL;
}
static void retire(struct flow *f) {
    atomic_store(&f->relay->cancelled, 1);
    close(f->fd);
    rtx_done(&f->outstanding);
    release(f->relay);
    f->relay = NULL;
}
static int same(const struct flow_key *a, const struct flow_key *b) {
    return a->v6 == b->v6 && a->sport == b->sport && a->dport == b->dport &&
        !memcmp(flow_src_bytes(a), flow_src_bytes(b), flow_alen(a)) &&
        !memcmp(flow_dst_bytes(a), flow_dst_bytes(b), flow_alen(a));
}
static void reply(const struct tun_dev *tun, const struct flow_key *k, uint32_t seq,
                  uint32_t ack, int flags, const unsigned char *data, size_t n, unsigned wnd) {
    unsigned char pkt[TUN_MTU];
    size_t len = k->v6 ?
        tcp_build6(pkt, sizeof(pkt), k->dst6, k->src6, k->dport, k->sport, seq, ack,
                   flags, data, n, wnd, (flags & TCP_SYN) ? TUN_MTU - 60 : 0, -1) :
        tcp_build(pkt, sizeof(pkt), k->dst, k->src, k->dport, k->sport, seq, ack,
                  flags, data, n, wnd, (flags & TCP_SYN) ? TUN_MSS : 0, -1);
    if (len) tun_write_ctl(tun, pkt, len);
}
static void send_segment(const struct tun_dev *tun, struct flow *f, int flags,
                         uint32_t seq, const unsigned char *data, size_t n) {
    reply(tun, &f->relay->key, seq, f->recv_next, flags | TCP_ACK, data, n,
          f->paused ? 0 : WINDOW);
}
static void reset(const struct tun_dev *tun, struct flow *f) {
    send_segment(tun, f, TCP_RST, f->syn_sent ? f->send_next : 0, NULL, 0);
    retire(f);
}
static unsigned peer_mss(const unsigned char *pkt, size_t off, int v6) {
    size_t i = (v6 ? 40 : (pkt[0] & 15) * 4) + 20;
    while (i < off && pkt[i]) {
        if (pkt[i] == 1) { ++i; continue; }
        if (i + 2 > off || pkt[i+1] < 2 || i + pkt[i+1] > off) break;
        if (pkt[i] == 2 && pkt[i+1] == 4) {
            unsigned m = pkt[i+2] * 256u + pkt[i+3];
            unsigned max = v6 ? TUN_MTU - 60 : TUN_MSS;
            if (m) return m < max ? m : max;
        }
        i += pkt[i+1];
    }
    return v6 ? 1220 : 536;
}
static int start(struct host_tun *vpn, struct flow *f, const struct flow_key *k, unsigned mss) {
    if (!f || atomic_load(&workers) >= FLOWS) return -1;
    if (vpn->filter(vpn->context, k, 0)) {
        atomic_fetch_add(&vpn->blocked, 1);
        return -1;
    }
    *f = (struct flow){.recv_next=k->seq+1, .mss=mss, .last=now_ms()};
    if (getrandom(&f->send_next, sizeof(f->send_next), 0) != sizeof(f->send_next)) return -1;
    int pair[2];
    if (socketpair(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC | SOCK_NONBLOCK, 0, pair)) return -1;
    struct relay *r = calloc(1, sizeof(*r));
    if (!r || rtx_init(&f->outstanding, WINDOW)) {
        close(pair[0]); close(pair[1]); free(r);
        return -1;
    }
    r->vpn = vpn;
    r->key = *k;
    r->fd = pair[1];
    atomic_init(&r->refs, 2);
    atomic_init(&r->ready, 0);
    atomic_init(&r->cancelled, 0);
    f->relay = r;
    f->fd = pair[0];
    pthread_t tid;
    atomic_fetch_add(&workers, 1);
    if (pthread_create(&tid, NULL, relay_thread, r)) {
        atomic_fetch_sub(&workers, 1);
        close(pair[1]);
        release(r);
        retire(f);
        return -1;
    }
    pthread_detach(tid);
    return 0;
}

static void tcp_input(struct host_tun *vpn, const struct tun_dev *tun, struct flow *flows,
                      const struct flow_key *k, const unsigned char *pkt, size_t off, size_t n) {
    struct flow *f = NULL, *empty = NULL;
    for (int i = 0; i < FLOWS; ++i) {
        if (!flows[i].relay) empty = &flows[i];
        else if (same(k, &flows[i].relay->key)) { f = &flows[i]; break; }
    }
    int flags = k->tcp_flags;
    if (flags & TCP_RST) {
        if (f && k->seq == f->recv_next) retire(f);
        return;
    }
    if (!f) {
        if ((flags & (TCP_SYN|TCP_ACK|TCP_FIN)) == TCP_SYN && k->sport && k->dport &&
            !start(vpn, empty, k, peer_mss(pkt, off, k->v6))) return;
        if (flags & TCP_ACK) reply(tun, k, k->ack, 0, TCP_RST, NULL, 0, 0);
        else reply(tun, k, 0, k->seq + n + !!(flags&TCP_SYN) + !!(flags&TCP_FIN),
                   TCP_RST|TCP_ACK, NULL, 0, 0);
        return;
    }
    if (!f->syn_sent) return;
    if (flags & TCP_SYN) {
        if (!f->established && k->seq == f->relay->key.seq)
            send_segment(tun, f, TCP_SYN, f->send_next-1, NULL, 0);
        else send_segment(tun, f, 0, f->send_next, NULL, 0);
        return;
    }
    if (!(flags & TCP_ACK)) return;
    /* Unsigned sequence differences also handle wraparound. Only in-order
     * bytes enter the stream. Duplicate ACKs ask the local kernel to retry. */
    uint32_t skip = f->recv_next - k->seq;
    if (skip > n || (skip && skip == n && !(flags & TCP_FIN)) ||
        (int32_t)(k->ack - f->send_next) > 0) {
        send_segment(tun, f, 0, f->send_next, NULL, 0);
        return;
    }
    if (!f->established) {
        if (k->ack != f->send_next) return;
        f->established = 1;
        f->retry = 0;
    }
    if (f->sent_fin) {
        if (k->ack == f->send_next) f->fin_acked = 1;
    } else {
        uint32_t base = f->send_next - f->outstanding.len;
        uint32_t advance = k->ack - base;
        if (advance > f->outstanding.len) return;
        if (advance) {
            rtx_drop(&f->outstanding, advance);
            f->retries = 0;
            f->retry = f->outstanding.len ? now_ms() + RTO : 0;
        }
    }
    f->last = now_ms();
    f->window = k->window; /* no window scale negotiated */
    if (n > skip && !f->client_fin && !f->paused) {
        ssize_t sent = send(f->fd, pkt+off+skip, n-skip, MSG_NOSIGNAL|MSG_DONTWAIT);
        if (sent > 0) {
            f->recv_next += sent;
            atomic_fetch_add(&vpn->tx, sent);
        } else if (errno == EAGAIN || errno == EWOULDBLOCK) f->paused = 1;
        else if (errno != EINTR) { reset(tun, f); return; }
    }
    if ((flags & TCP_FIN) && !f->client_fin && k->seq + n == f->recv_next) {
        f->client_fin = 1;
        ++f->recv_next;
        shutdown(f->fd, SHUT_WR);
    }
    if (n || (flags & TCP_FIN)) send_segment(tun, f, 0, f->send_next, NULL, 0);
    if (f->fin_acked && f->client_fin) retire(f);
}

static void progress(const struct tun_dev *tun, struct flow *f, short events, int64_t now) {
    int status = atomic_load(&f->relay->ready);
    if (status < 0 || now - f->last > (f->established ? IDLE : 20000) ||
        (events & (POLLERR|POLLNVAL))) { reset(tun, f); return; }
    if (!status) return;
    if (!f->syn_sent) {
        f->syn_sent = 1;
        send_segment(tun, f, TCP_SYN, f->send_next++, NULL, 0);
        f->retry = now + RTO;
        return;
    }
    if (f->paused && (events & POLLOUT)) {
        f->paused = 0;
        send_segment(tun, f, 0, f->send_next, NULL, 0);
    }
    if (f->retry && now >= f->retry && !f->fin_acked) {
        if (f->retries++ >= 12) { reset(tun, f); return; }
        if (f->outstanding.len) {
            const unsigned char *p;
            size_t n = rtx_peek(&f->outstanding, f->mss, &p);
            send_segment(tun, f, TCP_PSH, f->send_next-f->outstanding.len, p, n);
        } else send_segment(tun, f, f->sent_fin ? TCP_FIN : TCP_SYN, f->send_next-1, NULL, 0);
        f->retry = now + (RTO << (f->retries > 4 ? 4 : f->retries));
    }
    if (!f->established || f->sent_fin) return;
    if (f->remote_eof) {
        if (!f->outstanding.len) {
            f->sent_fin = 1;
            f->retries = 0;
            f->retry = now + RTO;
            send_segment(tun, f, TCP_FIN, f->send_next++, NULL, 0);
        }
        return;
    }
    if (!(events & (POLLIN|POLLHUP))) return;
    for (int i = 0; i < 16 && rtx_room(&f->outstanding); ++i) {
        unsigned limit = f->mss;
        if (f->window <= f->outstanding.len) {
            if (f->outstanding.len) break;
            limit = 1; /* zero window probe */
        } else if (limit > f->window - f->outstanding.len) limit = f->window - f->outstanding.len;
        if (limit > rtx_room(&f->outstanding)) limit = rtx_room(&f->outstanding);
        unsigned char buf[TUN_MSS];
        ssize_t n = read(f->fd, buf, limit);
        if (n < 0) {
            if (errno != EAGAIN && errno != EWOULDBLOCK && errno != EINTR) reset(tun, f);
            return;
        }
        if (!n) {
            /* Stop polling EOF while waiting for the last ACK. */
            f->remote_eof = 1;
            return;
        }
        if (!f->outstanding.len) { f->retry = now + RTO; f->retries = 0; }
        rtx_push(&f->outstanding, buf, n);
        send_segment(tun, f, TCP_PSH, f->send_next, buf, n);
        f->send_next += n;
        f->last = now;
        atomic_fetch_add(&f->relay->vpn->rx, n);
    }
}

static size_t udp_bytes(const unsigned char *pkt, size_t n) {
    struct flow_key k;
    size_t off;
    return !ip_parse(pkt,n,&k,&off) && k.proto == 17 ? n-off : 0;
}
int host_tun_pump(struct host_tun *vpn, int fd, int udp_fd) {
    struct tun_dev tun = {.fd=fd};
    int flags = fcntl(fd, F_GETFL);
    if (flags < 0 || fcntl(fd, F_SETFL, flags | O_NONBLOCK)) return 2;
    struct flow flows[FLOWS] = {0};
    struct pollfd p[FLOWS+2];
    unsigned char pkt[TUN_FRAME_MAX];
    while (!atomic_load(&vpn->stop)) {
        p[0] = (struct pollfd){fd, POLLIN | (tun_wq_pending() ? POLLOUT : 0), 0};
        p[1] = (struct pollfd){udp_fd, POLLIN, 0};
        for (int i = 0; i < FLOWS; ++i) {
            struct flow *f = &flows[i];
            int events = 0;
            if (f->relay && f->established && !f->remote_eof) {
                if (f->paused) events |= POLLOUT;
                if (rtx_room(&f->outstanding) && (!f->outstanding.len ||
                    f->outstanding.len < f->window)) events |= POLLIN;
            }
            p[i+2] = (struct pollfd){events ? f->fd : -1, events, 0};
        }
        if (poll(p, FLOWS+2, 25) < 0) { if (errno == EINTR) continue; break; }
        if ((p[0].revents|p[1].revents) & (POLLERR|POLLHUP|POLLNVAL)) break;
        if ((p[0].revents & POLLOUT) && tun_wq_flush() < 0) break;
        int64_t now = now_ms();
        for (int i = 0; i < FLOWS; ++i)
            if (flows[i].relay) progress(&tun, &flows[i], p[i+2].revents, now);
        if (p[1].revents & POLLIN) {
            ssize_t n = read(udp_fd, pkt, sizeof(pkt));
            if (n > 0) {
                tun_write_ctl(&tun, pkt, n);
                atomic_fetch_add(&vpn->rx, udp_bytes(pkt, n));
            }
        }
        if (!(p[0].revents & POLLIN)) continue;
        ssize_t n = read(fd, pkt, sizeof(pkt));
        if (n < 0 && (errno == EAGAIN || errno == EINTR)) continue;
        if (n <= 0) break;
        struct flow_key key = {0};
        size_t off;
        if (!ip_parse(pkt, n, &key, &off) && key.proto == 6) {
            if (!key.frag) tcp_input(vpn, &tun, flows, &key, pkt, off, n-off);
        } else if (write(udp_fd, pkt, n) == n) atomic_fetch_add(&vpn->tx, udp_bytes(pkt, n));
    }
    for (int i = 0; i < FLOWS; ++i) if (flows[i].relay) retire(&flows[i]);
    tun_wq_free();
    return 1;
}
