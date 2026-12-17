/* Optional test double for environments that permit anonymous socketpair
 * read/write only. Track type at creation. Never linked into the library.
 * No INET sockets, actual socket metadata queries or half-close in this mode. */
#include <assert.h>
#include <fcntl.h>
#include <string.h>
#include <stdatomic.h>
#include <sys/socket.h>
#include <unistd.h>

static atomic_int types[4096];
int __real_socketpair(int, int, int, int *);
int __wrap_socketpair(int family, int type, int proto, int *pair) {
    assert(family == AF_UNIX);
    int rc = __real_socketpair(family, type, proto, pair);
    if (!rc) for (int i=0; i<2; ++i) {
        assert(pair[i] < 4096);
        types[pair[i]] = type & ~(SOCK_NONBLOCK|SOCK_CLOEXEC);
    }
    return rc;
}
int __wrap_getsockopt(int fd, int level, int name, void *val, socklen_t *len) {
    assert(level==SOL_SOCKET && name==SO_TYPE && *len==sizeof(int));
    assert(fd>=0 && fd<4096 && types[fd]);
    *(int *)val = types[fd];
    return 0;
}
int __wrap_getsockname(int fd, struct sockaddr *addr, socklen_t *len) {
    assert(fd>=0 && fd<4096 && types[fd] && *len>=sizeof(*addr));
    addr->sa_family = AF_UNIX;
    return 0;
}
ssize_t __wrap_recv(int fd, void *buf, size_t n, int flags) {
    if (flags & MSG_DONTWAIT) assert(!fcntl(fd,F_SETFL,fcntl(fd,F_GETFL)|O_NONBLOCK));
    if (flags & MSG_TRUNC) {
        unsigned char packet[65536];
        ssize_t got = read(fd,packet,sizeof(packet));
        if (got > 0) memcpy(buf,packet,(size_t)got < n ? (size_t)got : n);
        return got;
    }
    return read(fd,buf,n);
}
ssize_t __wrap_send(int fd, const void *buf, size_t n, int flags) {
    if (flags & MSG_DONTWAIT) assert(!fcntl(fd,F_SETFL,fcntl(fd,F_GETFL)|O_NONBLOCK));
    return write(fd,buf,n);
}
