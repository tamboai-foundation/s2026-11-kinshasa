package ai.tambo.foundation.ngoma.users.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Contrôle et écritures d'un numéro de téléphone (isValidPhone, normalizePhone, phoneVariants), testés sans base de données
class PhoneTest {

    @Test
    fun `un vrai numéro est accepté, avec ou sans indicatif`() {
        listOf(
            "+237 690 00 00 01",
            "(+237) 690.00.00.01",
            "+237-690-00-00-01",
            "00237 690 00 00 01",
            "690 00 00 01",
            "0690000001",
            "+243 81 234 5678",
            "+237 690 00 00 01",
        ).forEach { assertTrue(it, isValidPhone(it)) }
    }

    @Test
    fun `un numéro avec des lettres ou des signes est refusé`() {
        listOf("abc12345678", "69000000a", "690 00 00 01 ext 2", "690#000001", "690_000_001", "", "   ")
            .forEach { assertFalse(it, isValidPhone(it)) }
    }

    @Test
    fun `un numéro trop court, trop long ou mal placé est refusé`() {
        listOf("1234567", "+2376900000011234567", "+0237690000001", "+237+690000001", "690+000001")
            .forEach { assertFalse(it, isValidPhone(it)) }
    }

    @Test
    fun `une suite évidente est refusée`() {
        listOf("11111111", "0000000000", "12345678", "123456789", "87654321", "+1111111111")
            .forEach { assertFalse(it, isValidPhone(it)) }
    }

    @Test
    fun `espaces, tirets, points, parenthèses et 00 donnent la même écriture`() {
        listOf(
            "+237690000001",
            " +237 690 00 00 01 ",
            "+237-690-00-00-01",
            "(+237) 690.00.00.01",
            "00237 690 00 00 01",
        ).forEach { assertEquals(it, "+237690000001", normalizePhone(it)) }
        assertEquals("690000001", normalizePhone("690 00 00 01"))
        assertEquals("0690000001", normalizePhone("0690 00 00 01"))
    }

    @Test
    fun `avec l indicatif on retrouve aussi le numéro écrit sans indicatif`() {
        val variants = phoneVariants("+237690000001")
        assertTrue(variants.exact.containsAll(listOf("+237690000001", "690000001", "0690000001")))
        assertTrue(variants.patterns.isEmpty())
    }

    @Test
    fun `sans l indicatif on retrouve aussi le numéro écrit avec un indicatif de 1 à 3 chiffres`() {
        val variants = phoneVariants("0690000001")
        assertTrue(variants.exact.containsAll(listOf("0690000001", "690000001")))
        assertEquals(setOf("+_690000001", "+__690000001", "+___690000001"), variants.patterns)
    }
}
