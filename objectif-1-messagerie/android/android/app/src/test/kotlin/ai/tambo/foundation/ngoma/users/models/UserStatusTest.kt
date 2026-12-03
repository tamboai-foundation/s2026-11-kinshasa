package ai.tambo.foundation.ngoma.users.models

import ai.tambo.foundation.ngoma.users.models.User.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Règles de l'état du compte (User.Status), testées sans base de données
class UserStatusTest {

    @Test
    fun `un compte actif peut être bloqué ou supprimé`() {
        assertTrue(Status.ACTIVE.canChangeTo(Status.BLOCKED))
        assertTrue(Status.ACTIVE.canChangeTo(Status.DELETED))
    }

    @Test
    fun `un compte bloqué peut être débloqué ou supprimé`() {
        assertTrue(Status.BLOCKED.canChangeTo(Status.ACTIVE))
        assertTrue(Status.BLOCKED.canChangeTo(Status.DELETED))
    }

    @Test
    fun `un compte supprimé ne change plus d état`() {
        Status.entries.forEach { assertFalse(Status.DELETED.canChangeTo(it)) }
    }

    @Test
    fun `garder le même état n est pas un changement`() {
        Status.entries.forEach { assertFalse(it.canChangeTo(it)) }
    }

    @Test
    fun `le texte de la base redonne le bon état`() {
        Status.entries.forEach { assertEquals(it, Status.fromText(it.name)) }
    }

    @Test
    fun `un texte inconnu compte comme bloqué`() {
        assertEquals(Status.BLOCKED, Status.fromText("active"))
        assertEquals(Status.BLOCKED, Status.fromText(""))
    }
}
