package app.litereader.ext.docx

import android.app.Service
import android.content.Intent
import android.os.IBinder
import app.litereader.api.DocumentEngine
import app.litereader.api.ExtensionHost
import app.litereader.api.ReaderExtension

/** Entry point the host instantiates (named in the manifest meta-data). */
class DocxExtension : ReaderExtension {
    override fun createEngine(host: ExtensionHost): DocumentEngine = DocxEngine(host.assets)
}

/** Never used at runtime; it only lets the host find this package via its intent filter. */
class ExtensionMarker : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
}
