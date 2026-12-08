package org.mcrf.client

import java.io.DataInputStream
import java.io.IOException
import java.net.*

internal object QaOwnedSocks {
 fun open(port:Int,password:String):Socket {
  val socket=Socket()
  try {
   socket.connect(InetSocketAddress("127.0.0.1",port),5000);socket.soTimeout=15000
   val input=DataInputStream(socket.getInputStream());val output=socket.getOutputStream()
   output.write(byteArrayOf(5,1,2));output.flush()
   if(input.readUnsignedByte()!=5||input.readUnsignedByte()!=2)throw IOException("QA_SOCKS_AUTH_METHOD")
   val user="owned".toByteArray();val pass=password.toByteArray()
   output.write(byteArrayOf(1,user.size.toByte())+user+byteArrayOf(pass.size.toByte())+pass);output.flush()
   if(input.readUnsignedByte()!=1||input.readUnsignedByte()!=0)throw IOException("QA_SOCKS_AUTH")
   return socket
  }catch(error:Throwable){socket.close();throw error}
 }
 fun command(socket:Socket,command:Int,host:Inet4Address,port:Int):InetSocketAddress {
  val output=socket.getOutputStream();val input=DataInputStream(socket.getInputStream())
  output.write(byteArrayOf(5,command.toByte(),0,1)+host.address+byteArrayOf((port shr 8).toByte(),port.toByte()));output.flush()
  if(input.readUnsignedByte()!=5)throw IOException("QA_SOCKS_VERSION")
  val reply=input.readUnsignedByte();input.readUnsignedByte();if(reply!=0)throw IOException("QA_SOCKS_REJECT_$reply")
  val address=when(input.readUnsignedByte()){
   1->InetAddress.getByAddress(ByteArray(4).also {input.readFully(it)})
   4->InetAddress.getByAddress(ByteArray(16).also {input.readFully(it)})
   else->throw IOException("QA_SOCKS_ADDRESS")
  }
  return InetSocketAddress(if(address.isAnyLocalAddress)InetAddress.getByName("127.0.0.1") else address,input.readUnsignedShort())
 }
 fun udp(socket:DatagramSocket,relay:InetSocketAddress,target:Inet4Address,port:Int,payload:ByteArray):ByteArray {
  val frame=byteArrayOf(0,0,0,1)+target.address+byteArrayOf((port shr 8).toByte(),port.toByte())+payload
  socket.send(DatagramPacket(frame,frame.size,relay))
  val reply=DatagramPacket(ByteArray(65535),65535);socket.receive(reply)
  if(reply.length<10||reply.data[0].toInt()!=0||reply.data[1].toInt()!=0||reply.data[2].toInt()!=0||reply.data[3].toInt()!=1)
   throw IOException("QA_SOCKS_UDP_FRAME")
  return reply.data.copyOfRange(10,reply.length)
 }
}
