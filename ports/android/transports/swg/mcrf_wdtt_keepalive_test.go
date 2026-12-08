package main

import (
	"context"
	"io"
	"net"
	"os"
	"testing"
	"time"
)

type mcrfKeepaliveConn struct { mode string; packets [][]byte; pong bool; short bool }
func (c *mcrfKeepaliveConn) Write(p []byte)(int,error) {
	if c.short { return 0,nil }
	c.packets=append(c.packets,append([]byte(nil),p...))
	if len(p)>0&&p[0]==keepaliveByte&&((c.mode=="legacy"&&len(p)==1)||(c.mode=="padded"&&len(p)>=25&&len(p)<=44)) {c.pong=true}
	return len(p),nil
}
func(c *mcrfKeepaliveConn) Read(p []byte)(int,error){if !c.pong{return 0,os.ErrDeadlineExceeded};p[0]=keepaliveByte;return 1,nil}
func(c *mcrfKeepaliveConn) Close()error{return nil}
func(c *mcrfKeepaliveConn) LocalAddr()net.Addr{return &net.UDPAddr{}}
func(c *mcrfKeepaliveConn) RemoteAddr()net.Addr{return &net.UDPAddr{}}
func(c *mcrfKeepaliveConn) SetDeadline(time.Time)error{return nil}
func(c *mcrfKeepaliveConn) SetReadDeadline(time.Time)error{return nil}
func(c *mcrfKeepaliveConn) SetWriteDeadline(time.Time)error{return nil}
func TestMcrfWdttKeepaliveConfirmsLegacyAndPaddedServers(t *testing.T){
	for _,mode:=range []string{"legacy","padded"}{
		c:=&mcrfKeepaliveConn{mode:mode}
		var padded bool
		if err:=mcrfWdttConfirmConnectionPath(context.Background(),c,&padded);err!=nil{t.Fatalf("%s: %v",mode,err)}
		if padded!=(mode=="padded"){t.Fatal("wrong negotiated mode")}
		if err:=mcrfWdttWriteKeepalive(c,padded);err!=nil{t.Fatal(err)}
		if mode=="legacy" {for _,packet:=range c.packets{if len(packet)!=1{t.Fatal("strict legacy server received padded packet")}}} else {
		 if len(c.packets)!=3||len(c.packets[0])!=1{t.Fatal("missing legacy attempt")}
		 for _,packet:=range c.packets[1:]{if len(packet)<25||len(packet)>44||packet[0]!=keepaliveByte{t.Fatal("wrong padded framing")}}
		}
	}
}
func TestMcrfWdttKeepaliveStillRequiresActualPong(t *testing.T){
	if confirmConnectionPath(context.Background(),&mcrfKeepaliveConn{})==nil{t.Fatal("silent server must not become ready")}
}
func TestMcrfWdttKeepaliveRejectsShortWrite(t *testing.T){
	for _,padded:=range []bool{false,true}{if err:=mcrfWdttWriteKeepalive(&mcrfKeepaliveConn{short:true},padded);err!=io.ErrShortWrite{t.Fatal("short probe write was accepted")}}
}
func TestMcrfWdttKeepaliveCancellationNeverWrites(t *testing.T){
 ctx,cancel:=context.WithCancel(context.Background());cancel()
 conn:=&mcrfKeepaliveConn{mode:"padded"};var padded bool
 if err:=mcrfWdttConfirmConnectionPath(ctx,conn,&padded);err!=context.Canceled{t.Fatal("cancellation lost")}
 if len(conn.packets)!=0{t.Fatal("cancelled session sent keepalive")}
}
