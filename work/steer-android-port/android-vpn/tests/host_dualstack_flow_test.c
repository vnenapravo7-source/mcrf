/* Queued whole-P1 assertion fixture, no Internet or physical TUN required.
 * A local pipe observes exact packet output; this is NOT device acceptance. */
#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <sys/socket.h>
#include "tun.h"
#include "ip6_packet.h"

int main(void) {
    _Static_assert(sizeof(struct flow_key) <= 64, "dual-family metadata must stay bounded");
    struct flow_key key={.v6=1,.proto=6,.sport=49001,.dport=443};
    key.src6[0]=0xfd;key.src6[15]=1;
    key.dst6[0]=0x20;key.dst6[1]=1;key.dst6[15]=9;
    unsigned char packet[1600],received[1600];
    const unsigned char body[]={0,1,2,255,7};
    size_t n=mcrf_ip6_tcp_build(packet,sizeof(packet),key.src6,key.dst6,
        key.sport,key.dport,0x12345678,0,TCP_SYN,4096,1440,7,NULL,0);
    struct flow_key parsed;size_t offset=0;
    assert(n==68&&ip_parse(packet,n,&parsed,&offset)==0&&offset==68);
    assert(parsed.v6 && !memcmp(key.src6,flow_src_bytes(&parsed),16) && !memcmp(key.dst6,flow_dst_bytes(&parsed),16)&&parsed.sport==49001&&parsed.dport==443);
    assert(parsed.seq==0x12345678&&parsed.ws_seen&&parsed.wscale==7);
    n=tcp_build6(packet,sizeof(packet),parsed.dst6,parsed.src6,parsed.dport,parsed.sport,1,parsed.seq+1,TCP_SYN|TCP_ACK,
        NULL,0,32768,1440,7);
    struct mcrf_ip6_packet decoded;
    assert(n==68&&!mcrf_ip6_parse(packet,n,&decoded));
    assert(!memcmp(decoded.src,key.dst6,16)&&!memcmp(decoded.dst,key.src6,16));
    assert(decoded.sport==443&&decoded.dport==49001&&decoded.seq==1&&decoded.ack==0x12345679);
    assert(tcp_build6(packet,67,key.dst6,key.src6,key.dport,key.sport,1,1,TCP_SYN|TCP_ACK,NULL,0,1,1440,7)==0);
    int ends[2];assert(!pipe(ends));struct tun_dev tun={.fd=ends[1]};
    n=tcp_build6(packet,sizeof(packet),key.dst6,key.src6,key.dport,key.sport,
                 2,9,TCP_ACK|TCP_PSH,body,sizeof(body),32768,0,-1);
    tun_write_ctl(&tun,packet,n);
    ssize_t count=read(ends[0],received,sizeof(received));
    assert(count==65&&!mcrf_ip6_parse(received,(size_t)count,&decoded));
    assert(decoded.payload_length==sizeof(body)&&!memcmp(received+decoded.payload_offset,body,sizeof(body)));
    assert(!udp_write_to_client6(&tun,key.dst6,key.src6,key.dport,key.sport,body,sizeof(body),1));
    count=read(ends[0],received,sizeof(received));
    assert(count==53&&!mcrf_ip6_parse(received,(size_t)count,&decoded));
    assert(decoded.protocol==17&&decoded.payload_length==5);
    assert(!udp_write_to_client6(&tun,key.dst6,key.src6,key.dport,key.sport,body,0,2));
    count=read(ends[0],received,sizeof(received));
    assert(count==48&&!mcrf_ip6_parse(received,(size_t)count,&decoded)&&decoded.payload_length==0);
    packet[0]=0x60;packet[4]=packet[5]=0;
    assert(ip_parse(packet,40,&parsed,&offset)!=0);
    close(ends[0]);close(ends[1]);
    struct flow_key ipv4={.dst=0x0100007f,.src=0x0200007f,.sport=55,.dport=80};
    n=tcp_build(packet,sizeof(packet),ipv4.dst,ipv4.src,ipv4.dport,ipv4.sport,8,9,TCP_ACK,body,sizeof(body),1024,0,-1);
    assert(n==45&&!ip_parse(packet,n,&parsed,&offset)&&!parsed.v6);
    assert(parsed.src==ipv4.dst&&parsed.dst==ipv4.src&&parsed.sport==80&&parsed.dport==55);
    puts("PASS: dual-family flow identity, TCP control/data/checksums, UDP output and fail-closed bounds");
    return 0;
}
