package fr.pepite.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** La sauvegarde d'une ancienne installation n'est jamais écrasée avant d'avoir été relue. */
@RunWith(RobolectricTestRunner::class)
class CollectionBackupTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun saved(dir: File) = File(dir, "backup/collection.json").readText()

    @Test
    fun reinstallRestoresOnceThenBacksUpAgain() {
        val phone = folder.newFolder("ancien")
        assertTrue(CollectionBackup.write(phone) { "collection" })

        // Réinstallation : Android ne remet que le dossier backup/.
        val fresh = folder.newFolder("neuf")
        File(phone, "backup").copyRecursively(File(fresh, "backup"))
        assertTrue(CollectionBackup.isPending(fresh))
        assertFalse("ne pas écraser avant relecture", CollectionBackup.write(fresh) { "vide" })
        assertEquals("collection", saved(fresh))

        var read: String? = null
        assertEquals(3, CollectionBackup.restoreIfPending(fresh) { read = it; 3 })
        assertEquals("collection", read)
        assertEquals("une seule fois", 0, CollectionBackup.restoreIfPending(fresh) { 3 })
        assertTrue(CollectionBackup.write(fresh) { "collection + 1" })
        assertEquals("collection + 1", saved(fresh))
    }

    @Test
    fun unreadableBackupIsKeptAside() {
        val dir = folder.newFolder()
        File(dir, "backup").mkdirs()
        File(dir, "backup/collection.json").writeText("abîmé")
        assertEquals(0, CollectionBackup.restoreIfPending(dir) { error("illisible") })
        assertEquals("abîmé", File(dir, "collection-illisible.json").readText())
        assertTrue(CollectionBackup.write(dir) { "neuf" })
    }
}
