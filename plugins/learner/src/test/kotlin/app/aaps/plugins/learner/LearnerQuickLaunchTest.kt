package app.aaps.plugins.learner

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class LearnerQuickLaunchTest {

    @Test
    fun goesBeforeTheConfigButton() {
        assertThat(LearnerQuickLaunch.withLearner("[{\"type\":\"wizard\"},{\"type\":\"quick_launch_config\"}]"))
            .isEqualTo("[{\"type\":\"wizard\"},{\"type\":\"plugin\",\"id\":\"LearnerPlugin\"},{\"type\":\"quick_launch_config\"}]")
    }

    @Test
    fun notAddedTwice() {
        assertThat(LearnerQuickLaunch.withLearner("[{\"type\":\"plugin\",\"id\":\"LearnerPlugin\"},{\"type\":\"quick_launch_config\"}]")).isNull()
    }

    @Test
    fun noConfigButtonOrEmpty() {
        assertThat(LearnerQuickLaunch.withLearner("[{\"type\":\"wizard\"}]")).isEqualTo("[{\"type\":\"wizard\"},${LearnerQuickLaunch.ENTRY}]")
        assertThat(LearnerQuickLaunch.withLearner("[]")).isEqualTo("[${LearnerQuickLaunch.ENTRY}]")
        assertThat(LearnerQuickLaunch.withLearner("not json")).isNull()
    }
}
