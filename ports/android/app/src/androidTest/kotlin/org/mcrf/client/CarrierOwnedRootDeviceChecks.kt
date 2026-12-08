package org.mcrf.client

import android.app.Instrumentation
import android.os.SystemClock
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

internal object CarrierOwnedRootDeviceChecks {
    fun run(test:Instrumentation):String {
        check(BuildConfig.DEBUG&&BuildConfig.ISOLATED_UI_FIXTURE)
        val directory=File(test.targetContext.cacheDir,"qa-owned-root-"+UUID.randomUUID()).apply {check(mkdir())}
        // Shell builtins only, no descendant. Its own ten-second bound also
        // retires the fixture if ownership capture itself is rejected.
        val argv=listOf("/system/bin/sh","-c","trap '' TERM; end=\$((SECONDS+10)); while [ \"\$SECONDS\" -lt \"\$end\" ]; do :; done")
        val child=ProcessBuilder(argv).directory(directory).redirectErrorStream(true).start()
        try {
            val owner=checkNotNull(CarrierOwnedRoot.capture(child,File(argv[0]),directory,argv))
            val began=SystemClock.elapsedRealtime()
            owner.terminate()
            check(child.waitFor(2,TimeUnit.SECONDS)&&!child.isAlive)
            check(child.exitValue()!=0)
            return "OWNED_ROOT_FORCE_PASS stopMs=${SystemClock.elapsedRealtime()-began} childDead=true"
        }finally {
            check(child.waitFor(12,TimeUnit.SECONDS))
            child.outputStream.close();child.inputStream.close();child.errorStream.close()
            check(directory.delete())
        }
    }
}
