package uk.jj.grabpro.play

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import uk.jj.grabpro.secure.Vault
import java.io.IOException

/**
 * Plays a file sealed in the vault, decrypting a block at a time as the player reads. Nothing plain is written
 * anywhere. If Grab Pro locks, reading stops at once. (As in Swarm Pro.)
 */
@UnstableApi
class VaultDataSource(private val ctx: Context, private val item: Vault.Item) : BaseDataSource(false) {
    private var reader: Vault.Reader? = null
    private var uri: Uri? = null
    private var pos = 0L
    private var remaining = 0L
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        uri = dataSpec.uri
        pos = dataSpec.position
        if (pos > item.size) throw IOException("Position past end of file")
        remaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) minOf(dataSpec.length, item.size - pos) else item.size - pos
        reader = Vault.reader(ctx, item)
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining <= 0L) return C.RESULT_END_OF_INPUT
        val r = reader ?: throw IOException("closed")
        val n = r.read(pos, buffer, offset, minOf(length.toLong(), remaining).toInt())
        if (n <= 0) return C.RESULT_END_OF_INPUT
        pos += n; remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        reader?.close(); reader = null
        if (opened) { opened = false; transferEnded() }
    }
}
