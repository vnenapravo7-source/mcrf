#include "host_tun.h"
#include <pthread.h>
#include <stdlib.h>
#include <sys/socket.h>
#include <unistd.h>

struct udp_worker {
    struct host_tun *vpn;
    int fd;
};

static int filter_udp(void *arg, const struct flow_key *key, int udp) {
    struct host_tun *vpn = arg;
    if (!udp || atomic_load(&vpn->stop)) return -1;
    if (!vpn->filter(vpn->context, key, 1)) return 0;
    atomic_fetch_add(&vpn->blocked, 1);
    return -1;
}

static void *run_udp(void *arg) {
    struct udp_worker *w = arg;
    struct tun_out out = {.device = "android-vpn", .name = "vpn"};
    stack_set_flow_filter(filter_udp, w->vpn);
    stack_run_fd(&out, &w->vpn->dialer, w->fd, NULL, NULL);
    atomic_store(&w->vpn->stop, 1);
    close(w->fd);
    free(w);
    return NULL;
}

int host_tun_run(struct host_tun *vpn, int borrowed_fd) {
    int pair[2];
    if (socketpair(AF_UNIX, SOCK_DGRAM | SOCK_CLOEXEC | SOCK_NONBLOCK, 0, pair)) return 2;
    struct udp_worker *w = malloc(sizeof(*w));
    if (w) *w = (struct udp_worker){vpn, pair[1]};
    pthread_t tid;
    if (!w || pthread_create(&tid, NULL, run_udp, w)) {
        close(pair[0]);
        close(pair[1]);
        free(w);
        return 2;
    }
    /* stack_run_fd has no stop API. Closing our endpoint cuts off both
     * directions. The isolated process owns the other end until worker death. */
    pthread_detach(tid);
    int rc = host_tun_pump(vpn, borrowed_fd, pair[0]);
    atomic_store(&vpn->stop, 1);
    close(pair[0]);
    return rc;
}
