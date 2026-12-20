package io.github.jmallus.guidage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReleveEchelleTest {

    // Plat, puis une montée de 1 000 m à 5 % entre 5 000 et 6 000 m, puis plat.
    private val profil = ElevationProfile(
        listOf(
            ProfilePoint(0.0, 100.0),
            ProfilePoint(5_000.0, 100.0),
            ProfilePoint(6_000.0, 150.0),
            ProfilePoint(10_000.0, 150.0),
        ),
    )

    @Test
    fun `une cote a sa place a un calage nul`() {
        val releve = ReleveEchelle.cote(profil, RouteClimb(5_000.0, 1_000.0, 5.0, 50.0))
        assertEquals(0.0, releve.calage, 1e-6)
        assertEquals(5.0, releve.penteProfil, 1e-6)
        assertEquals(5.0, releve.penteCalee, 1e-6)
    }

    @Test
    fun `une cote annoncee trop tot se recale plus loin`() {
        // Le pied annoncé 400 m avant la montée du profil : sous lui, le profil ne monte qu'à 3 %.
        val releve = ReleveEchelle.cote(profil, RouteClimb(4_600.0, 1_000.0, 5.0, 50.0))
        assertEquals(400.0, releve.calage, 1e-6)
        assertEquals(3.0, releve.penteProfil, 1e-6)
        assertEquals(5.0, releve.penteCalee, 1e-6)
    }

    @Test
    fun `une cote annoncee trop loin se recale en arriere`() {
        val releve = ReleveEchelle.cote(profil, RouteClimb(5_300.0, 1_000.0, 5.0, 50.0))
        assertEquals(-300.0, releve.calage, 1e-6)
    }

    @Test
    fun `le releve donne les trois longueurs et voit les cotes ecartees`() {
        val cote = RouteClimb(4_600.0, 1_000.0, 5.0, 50.0)
        val route = Route(
            name = "essai",
            totalDistance = 9_900.0,
            profile = profil,
            climbs = emptyList(),
            path = listOf(GeoPoint(45.0, 5.0), GeoPoint(45.0, 5.01)),
            climbsKaroo = listOf(cote),
        )
        val releve = ReleveEchelle.releve(route)
        assertEquals(9_900.0, releve.longueurAnnoncee, 1e-6)
        assertEquals(10_000.0, releve.longueurProfil!!, 1e-6)
        assertEquals(0, releve.cotesGardees)
        assertEquals(1, releve.cotes.size)
    }

    @Test
    fun `sans profil il n'y a ni longueur de profil ni cote`() {
        val route = Route("essai", 1_000.0, null, climbsKaroo = listOf(RouteClimb(0.0, 100.0, 5.0, 5.0)))
        val releve = ReleveEchelle.releve(route)
        assertNull(releve.longueurProfil)
        assertEquals(0, releve.cotes.size)
    }
}
