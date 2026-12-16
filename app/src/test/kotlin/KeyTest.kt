import dev.shadow.omnisight.*
import org.junit.Assert.*
import org.junit.Test

class KeyTest {
    @Test fun mapping() {
        assertEquals("pr_merged", keyOf("PullRequestEvent", "closed", merged = true))
        assertEquals("pr_merged", keyOf("PullRequestEvent", "merged"))
        assertEquals("pr_closed", keyOf("PullRequestEvent", "closed", merged = false))
        assertEquals("pr_opened", keyOf("PullRequestEvent", "opened"))
        assertEquals("tag_new", keyOf("CreateEvent", refType = "tag"))
        assertEquals("branch_new", keyOf("CreateEvent", refType = "branch"))
        assertEquals("discussion", keyOf("DiscussionEvent"))
        assertEquals("deployment", keyOf("DeploymentEvent"))
        assertEquals("review_approved", keyOf("PullRequestReviewEvent", state = "APPROVED"))
        assertEquals("review_changes", keyOf("PullRequestReviewEvent", state = "changes_requested"))
        assertNull(keyOf("UnknownEvent"))
    }
}
