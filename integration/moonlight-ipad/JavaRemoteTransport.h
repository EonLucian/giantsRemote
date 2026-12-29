#pragma once
#include <sys/socket.h>
#include <arpa/inet.h>
#include <errno.h>
#include <unistd.h>
#include <string.h>
extern int GRUseEmbedded(void);
extern int GRGoBegin(const char *ip, int port);
extern int GRGoRTSP(int descriptor);
extern int GRGoUDP(int hostPort,int localPort);

static inline int GRLocalRTSP(void) {
    int pair[2];
    if (socketpair(AF_UNIX,SOCK_STREAM,0,pair)) return -1;
    int on=1;
    setsockopt(pair[0],SOL_SOCKET,SO_NOSIGPIPE,&on,sizeof(on));
    // The transport owns pair[1] even if establishing a stream failed.
    if (GRGoRTSP(pair[1])) return pair[0];
    close(pair[0]);
    errno=EHOSTUNREACH;
    return -1;
}

static inline int GRLocalDatagram(int fd, int remotePort) {
    struct sockaddr_in local={0};
    socklen_t size=sizeof(local);
    if (getsockname(fd,(struct sockaddr *)&local,&size) || local.sin_family!=AF_INET ||
        local.sin_addr.s_addr!=htonl(INADDR_LOOPBACK) || !local.sin_port) return 0;
    return GRGoUDP(remotePort,ntohs(local.sin_port));
}
