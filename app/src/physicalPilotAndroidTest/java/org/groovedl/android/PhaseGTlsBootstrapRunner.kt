package org.groovedl.android

import android.app.Application
import android.os.Bundle
import androidx.test.runner.AndroidJUnitRunner

/** Only this separate audited runner may suppress pilot Application.onCreate. */
class PhaseGTlsBootstrapRunner : AndroidJUnitRunner() {
    private var bootstrap=false
    override fun onCreate(arguments:Bundle) {
        val selected=arguments.getString("class")
        bootstrap=arguments.getString("phaseGTlsBootstrap")=="confirmed"
        val classes=setOf("org.groovedl.android.PhaseGTlsBootstrapTest","org.groovedl.android.PhaseGTlsBootstrapTest#bootstrapStartsWithoutMusicOrCredentialStores")
        if(bootstrap)require(selected in classes)
        else require(arguments.getString("phaseGTlsBootstrap")==null&&selected !in classes)
        super.onCreate(arguments)
    }
    override fun callApplicationOnCreate(app:Application) {
        require(app.packageName=="org.groovedl.android.physicalpilot")
        if(!bootstrap){super.callApplicationOnCreate(app);return}
        // Do not initialize library/provider/vault/UI composition before TLS proof.
        // Android attaches the distinct pilot Application, but no music work starts.
    }
}
