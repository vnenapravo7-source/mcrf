package org.mcrf.client

import org.mcrf.engine.protocol.pipe.v1.PacketPipeBackend

/** Exact declaration only, no capability inferred from main/module version. */
internal object PacketPipeAdmission {
    const val FLOW_METADATA="org.mcrf.engine.protocol.flow-adapter"
    const val FLOW_CAPABILITY="owned_wg_flow_adapter_v1"
    const val FLOW_BINARY="libwgflow.so"
    fun admitted(value:Any?):Boolean {
        if(value==null)return false
        require(value is String&&value==PacketPipeBackend.CAPABILITY){"PACKET_PIPE_UNKNOWN_CAPABILITY"}
        return true
    }

    fun relayAdmitted(value:Any?, packetPipe:Boolean):Boolean {
        if(value==null)return false
        require(value is String&&value==PacketPipeBackend.Relay.CAPABILITY){"PACKET_RELAY_UNKNOWN_CAPABILITY"}
        require(packetPipe){"PACKET_RELAY_WITHOUT_PACKET_PIPE"}
        return true
    }

    fun flowAdmitted(value:Any?,packetPipe:Boolean):Boolean {
        if(value==null)return false
        require(value is String&&value==FLOW_CAPABILITY){"PACKET_FLOW_UNKNOWN_CAPABILITY"}
        require(packetPipe){"PACKET_FLOW_WITHOUT_PACKET_PIPE"}
        return true
    }

    fun nativeEntries(abi:String,flowAdapter:Boolean):List<String> =
        listOf("lib/$abi/libmcrfwg.so") + if(flowAdapter)listOf("lib/$abi/$FLOW_BINARY")else emptyList()
}
