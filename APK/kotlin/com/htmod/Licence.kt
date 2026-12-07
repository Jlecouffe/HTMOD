/*
 * HTMOD Android : cle d'activation de la version « free » (android\build.ps1 -Keys <fichier de cles>).
 * L'APK ne contient que les empreintes SHA-256 des cles (LICENCE_HASHES, fichier genere par build.ps1),
 * jamais les cles elles-memes. Version normale : liste vide, aucune cle demandee.
 * Verification hors ligne : une cle reste valable sur plusieurs telephones (pas de serveur pour la griller).
 */
package com.htmod

import java.security.MessageDigest

object Licence {
    private const val SALT = "htmod-free:"
    private const val PREF = "licence"

    /** Vrai pour la version « free » : une cle est demandee au premier lancement. */
    fun required(): Boolean = LICENCE_HASHES.isNotEmpty()

    /** Cle sans tirets ni espaces, en majuscules (« htm-ab12-… » = « HTMAB12… »). */
    fun normalize(key: String): String = key.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }

    fun valid(key: String): Boolean {
        val n = normalize(key)
        if (n.isEmpty()) return false
        return hash(n) in LICENCE_HASHES || hash("HTM$n") in LICENCE_HASHES // prefixe « HTM- » oublie
    }

    private fun hash(n: String): String =
        MessageDigest.getInstance("SHA-256").digest((SALT + n).toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    /** Appli utilisable : version normale, ou cle valide deja enregistree (reverifiee a chaque lancement). */
    fun ok(): Boolean = !required() || valid(Prefs.get(PREF, ""))

    /** Enregistre la cle si elle est valide. */
    fun activate(key: String): Boolean {
        if (!valid(key)) return false
        Prefs.commit(PREF, key)
        return true
    }
}
