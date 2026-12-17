/* Queued whole-P1 numeric target framing, no socket/provider/credentials. */
#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include "vless_proto.h"
#include "pxwire.h"

int main(void){
    uint8_t uuid[16]={0},ip[16]={0x20,1,0xd,0xb8},out[80],old[80],ip4[4]={192,0,2,7};
    ip[15]=42;
    size_t n=vless_build_request_a(uuid,VLESS_CMD_TCP,NULL,ip,16,443,NULL,out,sizeof(out));
    assert(n==38&&out[18]==VLESS_CMD_TCP&&out[19]==1&&out[20]==0xbb&&out[21]==VLESS_ADDR_IPV6);
    assert(!memcmp(out+22,ip,16));
    memset(out,0x5a,sizeof(out));
    assert(!vless_build_request_a(uuid,VLESS_CMD_TCP,NULL,ip,16,443,NULL,out,37)&&out[37]==0x5a);
    assert(!vless_build_request_a(uuid,VLESS_CMD_TCP,NULL,ip,5,443,NULL,out,sizeof(out)));
    n=vless_build_request(uuid,VLESS_CMD_UDP,NULL,ip4,53,NULL,old,sizeof(old));
    assert(n==26&&n==vless_build_request_a(uuid,VLESS_CMD_UDP,NULL,ip4,4,53,NULL,out,sizeof(out))&&!memcmp(old,out,n));
    n=vless_build_request_a(uuid,VLESS_CMD_MUX,NULL,NULL,0,0,NULL,out,sizeof(out));
    assert(n==19&&out[18]==VLESS_CMD_MUX); /* Mux has no target address. */
    n=px_socks_addr(out,1,ip,443);
    assert(n==19&&out[0]==4&&!memcmp(out+1,ip,16)&&out[17]==1&&out[18]==0xbb);
    n=px_socks_addr(out,0,ip4,53);
    assert(n==7&&out[0]==1&&!memcmp(out+1,ip4,4)&&out[5]==0&&out[6]==53);
    puts("PASS: VLESS and SOCKS numeric IPv6/IPv4 framing, target bounds and mux separation");return 0;
}
