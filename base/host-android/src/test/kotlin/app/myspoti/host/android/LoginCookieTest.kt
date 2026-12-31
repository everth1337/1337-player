package app.myspoti.host.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LoginCookieTest {
    // Made up: the shape of a session, not one.
    private val value = "AQ" + "Test_value-0".repeat(12)
    private val other = "ZZ" + "Other_value-1".repeat(12)

    @Test fun `the value alone, however it was copied`() {
        assertEquals(value, LoginCookie.parse(value))
        assertEquals(value, LoginCookie.parse("  $value\n"))
        assertEquals(value, LoginCookie.parse("\"$value\""))
    }

    @Test fun `with its name, or in a whole Cookie header, only the session is taken`() {
        assertEquals(value, LoginCookie.parse("sp_dc=$value"))
        assertEquals(value, LoginCookie.parse("Cookie: sp_t=$other; sp_dc=$value; sp_key=$other"))
        assertEquals(value, LoginCookie.parse("sp_dc: \"$value\""))
    }

    @Test fun `the row of the browser's cookies table and a cookies txt`() {
        assertEquals(value, LoginCookie.parse("sp_dc\t$value\t.spotify.com\t/\t2027-12-31T10:00:00.000Z\t180\t✓\t✓"))
        assertEquals(value, LoginCookie.parse(
            ".spotify.com\tTRUE\t/\tTRUE\t1830000000\tsp_t\t$other\n.spotify.com\tTRUE\t/\tTRUE\t1830000000\tsp_dc\t$value\n"))
    }

    @Test fun `a cookie extension's export, fields in any order`() {
        assertEquals(value, LoginCookie.parse(
            """[{"domain":".spotify.com","name":"sp_t","value":"$other"},{"domain":".spotify.com","name":"sp_dc","path":"/","value":"$value"}]"""))
        assertEquals(value, LoginCookie.parse("""[ { "value" : "$value", "name" : "sp_dc" }, { "value": "$other", "name": "sp_key" } ]"""))
    }

    @Test fun `anything else is no session`() {
        assertNull(LoginCookie.parse(""))
        assertNull(LoginCookie.parse("sp_dc"))
        assertNull(LoginCookie.parse("sp_dc=short"))
        assertNull(LoginCookie.parse("sp_key=$other; my_sp_dc=$other"))
        assertNull(LoginCookie.parse("https://open.spotify.com/track/${"a".repeat(80)}?si=1"))
        assertNull(LoginCookie.parse("""[{"name":"sp_key","value":"$other"}]"""))
    }

    @Test fun `a session Spotify does not take is known by the address it answers with`() {
        assertTrue(LoginCookie.refused("https://open.spotify.com/?_authfailed=1"))
        assertTrue(LoginCookie.refused("https://open.spotify.com/intl-de/?a=b&_authfailed=1#x"))
        assertFalse(LoginCookie.refused("https://open.spotify.com/"))
        assertFalse(LoginCookie.refused("https://open.spotify.com/?_authfailed=10"))
        assertFalse(LoginCookie.refused(""))
    }

    @Test fun `nothing pasted can add an attribute or a second cookie`() {
        assertEquals(value, LoginCookie.parse("sp_dc=$value; Domain=.evil.example"))
        assertNull(LoginCookie.parse("$value; Domain=.evil.example"))
        assertThrows(IllegalArgumentException::class.java) { LoginCookie.setCookie("$value; Domain=.evil.example") }
        val set = LoginCookie.setCookie(value)
        assertTrue(set.startsWith("sp_dc=$value; Domain=.spotify.com;"))
        assertTrue("Secure" in set && "HttpOnly" in set)
        assertFalse('\n' in set)
    }
}
