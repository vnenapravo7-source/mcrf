package org.mcrf.client

import java.io.File
import java.nio.file.Files

/** Retires only private APK rollback storage. Never visits profiles, history or cache. */
internal object RetiredVersionArchiveCleanup {
    fun eligible(firstInstall:Long,lastUpdate:Long,completedInstall:Long)=
        firstInstall>0 && lastUpdate>firstInstall && completedInstall!=firstInstall

    fun remove(noBackup:File,packages:Set<String>):Boolean {
        val root=File(noBackup,"version-archive")
        require(!Files.isSymbolicLink(noBackup.toPath()) && !Files.isSymbolicLink(root.toPath()))
        require(root.canonicalFile.parentFile==noBackup.canonicalFile)
        if(!root.exists())return true
        require(root.isDirectory)
        val directories=requireNotNull(root.listFiles())
        require(directories.size<=128)
        var complete=true
        for(dir in directories) {
            if(dir.name !in packages || Files.isSymbolicLink(dir.toPath()) ||
                dir.canonicalFile.parentFile!=root.canonicalFile || !dir.isDirectory) {complete=false;continue}
            val files=requireNotNull(dir.listFiles())
            require(files.size<=512)
            for(file in files) {
                val owned=file.name in setOf("versions.json","versions.json.new","archive.lock") ||
                    file.name.matches(Regex("[a-f0-9]{64}\\.apk")) ||
                    file.name.matches(Regex("capture-[0-9a-f-]{36}\\.tmp"))
                if(!owned || Files.isSymbolicLink(file.toPath()) || !file.isFile ||
                    file.canonicalFile.parentFile!=dir.canonicalFile) {complete=false;continue}
                if(!file.delete())complete=false
            }
            if(!dir.delete())complete=false
        }
        if(!root.delete())complete=false
        return complete
    }
}
