package org.mcrf.client

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class RetiredVersionArchiveCleanupTest {
    @Test fun onlyUpgradesAndOnlyOnceForTheSameInstallation() {
        assertFalse(RetiredVersionArchiveCleanup.eligible(100,100,-1))
        assertFalse(RetiredVersionArchiveCleanup.eligible(0,200,-1))
        assertTrue(RetiredVersionArchiveCleanup.eligible(100,200,-1))
        assertFalse(RetiredVersionArchiveCleanup.eligible(100,300,100))
        assertTrue(RetiredVersionArchiveCleanup.eligible(400,500,100))
    }
    @Test fun removesOnlyRetiredArchivesAndIsIdempotent() {
        val base=Files.createTempDirectory("retired-apks").toFile()
        try {
            val root=File(base,"no-backup").apply {mkdir()}
            val archive=File(root,"version-archive/org.example.app").apply {mkdirs()}
            for(name in listOf("a".repeat(64)+".apk","versions.json","archive.lock","capture-00000000-0000-0000-0000-000000000000.tmp"))File(archive,name).writeText("old APK")
            val kept=listOf(File(root,"history.enc"),File(base,"cache/update.apk"),File(base,"files/preferences.enc"))
            kept.forEach {it.parentFile.mkdirs();it.writeText("keep")}
            assertTrue(RetiredVersionArchiveCleanup.remove(root,setOf("org.example.app")))
            assertFalse(File(root,"version-archive").exists())
            assertTrue(RetiredVersionArchiveCleanup.remove(root,setOf("org.example.app")))
            kept.forEach {assertEquals("keep",it.readText())}
        }finally {base.deleteRecursively()}
    }
    @Test fun refusesSymlinkEscapeAndPreservesUnknownFiles() {
        val base=Files.createTempDirectory("retired-safe").toFile()
        try {
            val root=File(base,"no-backup").apply {mkdir()}
            val archive=File(root,"version-archive/org.example.app").apply {mkdirs()}
            val unknown=File(archive,"user-backup.zip").apply {writeText("keep")}
            assertFalse(RetiredVersionArchiveCleanup.remove(root,setOf("org.example.app")))
            assertTrue(unknown.isFile)
            val external=File(base,"outside").apply {mkdir()}
            val link=File(root,"version-archive/org.example.other")
            try {Files.createSymbolicLink(link.toPath(),external.toPath())}catch(_:UnsupportedOperationException){return}catch(_:java.nio.file.FileSystemException){return}
            val valuable=File(external,"b".repeat(64)+".apk").apply {writeText("keep")}
            assertFalse(RetiredVersionArchiveCleanup.remove(root,setOf("org.example.app","org.example.other")))
            assertEquals("keep",valuable.readText());Files.delete(link.toPath())
        }finally {base.deleteRecursively()}
    }
}
