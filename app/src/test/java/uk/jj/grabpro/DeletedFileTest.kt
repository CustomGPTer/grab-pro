package uk.jj.grabpro

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** A file deleted outside Grab Pro (in Gallery, say) must stop showing as if it were still there. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DeletedFileTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Test fun deletedFileIsSeenAsGone() {
        val dir = File(ctx.cacheDir, "Movies/Grab Pro").apply { mkdirs() }
        val f = File(dir, "clip.mp4").apply { writeBytes(ByteArray(64)) }
        assertTrue(pathStillThere(f.path))
        assertTrue(stillThere(ctx, Uri.fromFile(f).toString()))
        assertTrue(stillThere(ctx, f.path))
        f.delete()
        assertFalse(pathStillThere(f.path))
        assertFalse(stillThere(ctx, Uri.fromFile(f).toString()))
        assertFalse(stillThere(ctx, f.path))
    }

    @Test fun unreadableFolderNeverHidesFiles() {
        // If the folder itself can't be seen, Grab Pro can't tell, so the file stays listed.
        assertTrue(pathStillThere("/no/such/folder/clip.mp4"))
        assertTrue(pathStillThere(null))
    }

    @Test fun missingVaultItemIsGone() {
        assertFalse(stillThere(ctx, "vault:not-a-real-id"))
        val id = "abc"
        File(uk.jj.grabpro.secure.Vault.root(ctx), "$id.data").writeBytes(ByteArray(8))
        assertTrue(stillThere(ctx, "vault:$id"))
    }
}
