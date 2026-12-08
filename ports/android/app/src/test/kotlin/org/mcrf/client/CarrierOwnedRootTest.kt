package org.mcrf.client

import org.junit.Assert.*
import org.junit.Test

class CarrierOwnedRootTest {
    private val root=CarrierProcessGroupProof.Root(321,123,100,"456")
    private val argv=listOf("/installed/libbs.so","-config","/private/unique/config.json")
    private fun owned(value:CarrierProcessGroupProof.Root=root,uid:Int=10001,exe:String="/installed/libbs.so",
        cwd:String="/private/unique",args:List<String> =argv)=CarrierOwnedRoot.matches(value,123,uid,10001,exe,
        "/installed/libbs.so",cwd,"/private/unique",args,argv)
    @Test fun exactChildAndPrivateSubdirectoryAreAcceptedWithoutDedicatedGroup() {
        assertTrue(owned());assertTrue(owned(cwd="/private/unique/qThrone/qwdtt/session"))
    }
    @Test fun foreignParentUidExecutableAndSiblingDirectoryAreRejected() {
        assertFalse(owned(root.copy(parent=124)));assertFalse(owned(root.copy(pid=123)))
        assertFalse(owned(uid=10002));assertFalse(owned(exe="/installed/other.so"))
        assertFalse(owned(cwd="/private/unique-sibling"));assertFalse(owned(cwd="/private/previous"))
    }
    @Test fun ExactConfigurationAndCompleteArgvAreRequired() {
        assertFalse(owned(args=argv.dropLast(1)+"/private/previous/config.json"))
        assertFalse(owned(args=argv+"unexpected"));assertFalse(owned(args=argv.drop(1)))
    }
}
