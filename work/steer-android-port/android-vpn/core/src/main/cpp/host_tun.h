#pragma once
#include "stack.h"
#include <stdatomic.h>

/* All callbacks and contexts belong to a single isolated VPN worker process. */
struct host_tun {
    struct dialer dialer;
    stack_flow_filter_fn filter;
    void *context;
    atomic_bool stop;
    atomic_uint_fast64_t tx, rx, blocked;
};
int host_tun_run(struct host_tun *vpn, int borrowed_fd);
/* Packet pump, split out so tests can substitute the UDP peer. */
int host_tun_pump(struct host_tun *vpn, int fd, int udp_fd);
