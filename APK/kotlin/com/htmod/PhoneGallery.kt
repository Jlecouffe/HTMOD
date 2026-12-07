/*
 * HTMOD Android : copie des images SSTV recues dans la Galerie du telephone (Images/HTMod), par le
 * MediaStore : visible dans Galerie / Google Photos, sans autorisation (Android 10 et plus). Les PNG restent
 * aussi dans <resultats>/sstv (galerie de l'appli). Les images deja recues avant la 3.0 sont importees une
 * fois au premier lancement (une image deja presente dans la Galerie n'est pas recopiee).
 */
package com.htmod

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import java.io.File

object PhoneGallery {
    private const val FOLDER = "Pictures/HTMod"

    /** Copie une image PNG dans la Galerie ; renvoie une erreur ou null. */
    fun save(c: Context, f: File): String? {
        if (Build.VERSION.SDK_INT < 29) return tr("Galerie : Android 10 ou plus nécessaire")
        val cr = c.contentResolver
        val v = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, f.name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, FOLDER)
            put(MediaStore.Images.Media.DATE_TAKEN, f.lastModified())
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = try { cr.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v) } catch (e: Exception) { return e.message ?: e.toString() }
            ?: return tr("Galerie : enregistrement refusé")
        return try {
            cr.openOutputStream(uri)!!.use { out -> f.inputStream().use { it.copyTo(out) } }
            cr.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            null
        } catch (e: Exception) {
            try { cr.delete(uri, null, null) } catch (x: Exception) {}
            e.message ?: e.toString()
        }
    }

    /** Noms des images deja copiees dans Images/HTMod (par cette appli). */
    private fun existing(c: Context): Set<String> {
        val names = HashSet<String>()
        if (Build.VERSION.SDK_INT < 29) return names
        try {
            c.contentResolver.query(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                arrayOf(MediaStore.Images.Media.DISPLAY_NAME), MediaStore.Images.Media.RELATIVE_PATH + " LIKE ?", arrayOf("$FOLDER%"), null)?.use { cur ->
                while (cur.moveToNext()) cur.getString(0)?.let { names.add(it) }
            }
        } catch (e: Exception) {}
        return names
    }

    /** Import des images deja recues (une seule fois) ; renvoie le nombre d'images copiees, -1 en cas d'echec. */
    fun importOnce(c: Context, dir: File, log: (String) -> Unit) {
        if (Prefs.getBoolean("sstvGalleryImported", false) || Build.VERSION.SDK_INT < 29) return
        val files = dir.listFiles { _, n -> n.lowercase(java.util.Locale.ROOT).endsWith(".png") }?.sortedBy { it.name } ?: emptyList()
        val have = existing(c)
        var n = 0
        var err: String? = null
        for (f in files) {
            if (f.name in have) continue
            val e = save(c, f)
            if (e == null) n++ else err = e
        }
        if (err == null) Prefs.putBoolean("sstvGalleryImported", true)
        if (n > 0 || err != null) log(tr("SSTV : ") + n + tr(" image(s) existante(s) copiée(s) dans la Galerie (Images/HTMod)") + if (err != null) tr(" · erreur : ") + err else "")
    }
}
