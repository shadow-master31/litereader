package app.litereader

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import app.litereader.ui.ExtensionsViewModel
import app.litereader.ui.LiteReaderApp
import app.litereader.ui.LiteReaderTheme
import app.litereader.ui.ReaderViewModel

class MainActivity : ComponentActivity() {

    private val vm: ReaderViewModel by viewModels()
    private val extVm: ExtensionsViewModel by viewModels()

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            keepAccess(uri)
            vm.open(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handle(intent)
        setContent {
            LiteReaderTheme {
                LiteReaderApp(vm = vm, extVm = extVm, onPick = { picker.launch(arrayOf("*/*")) })
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // A reader may have been installed or removed while we were in the background.
        vm.refreshReaders()
        extVm.refreshInstalled()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    /** Handles "Open with LiteReader" from file managers, mail apps and browsers. */
    private fun handle(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) {
            intent.data?.let { vm.open(it) }
        }
    }

    /** Lets "Recent" reopen picker files after a restart. Not every provider allows it. */
    private fun keepAccess(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: Exception) {
            // Fine: Recent will fall back to the cached copy.
        }
    }
}
