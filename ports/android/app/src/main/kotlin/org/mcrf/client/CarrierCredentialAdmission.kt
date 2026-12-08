package org.mcrf.client

/** Foreground manual probes may use credentials; autonomous probes/candidates may not. */
internal object CarrierCredentialAdmission {
    const val FOREGROUND_NATIVE_ENV="MCRF_FOREGROUND_PROBE_CREDENTIALS_V1"
    fun allowed(backgroundAdmission:Boolean,serverProbe:Boolean,interactiveServerProbe:Boolean)=
        !backgroundAdmission||(serverProbe&&interactiveServerProbe)

    fun foregroundNative(kind:String,serverProbe:Boolean,interactiveServerProbe:Boolean,selected:Boolean)=
        kind in setOf("qwdtt","wdtt")&&serverProbe&&interactiveServerProbe&&selected

    fun configureNative(environment:MutableMap<String,String>,enabled:Boolean) {
        environment.remove(FOREGROUND_NATIVE_ENV)
        if(enabled)environment[FOREGROUND_NATIVE_ENV]="1"
    }
}
