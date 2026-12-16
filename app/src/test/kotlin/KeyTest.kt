import dev.shadow.omnisight.*
import org.junit.Assert.*
import org.junit.Test

class KeyTest {
    @Test fun mapping() {
        assertEquals("pr_merged", keyOf("PullRequestEvent", "closed", merged = true))
        assertEquals("pr_merged", keyOf("PullRequestEvent", "merged"))
        assertEquals("tag_new", keyOf("CreateEvent", refType = "tag"))
        assertNull(keyOf("UnknownEvent"))
    }
}
