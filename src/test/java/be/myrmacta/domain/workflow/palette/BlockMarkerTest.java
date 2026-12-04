package be.myrmacta.domain.workflow.palette;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class BlockMarkerTest {

    @Test
    void delegate() {
        assertThat(BlockMarker.delegate("${x}")).isEqualTo(new BlockMarker("${x}", null, null, false, false));
    }

    @Test
    void asyncDelegate() {
        assertThat(BlockMarker.asyncDelegate("${x}")).isEqualTo(new BlockMarker("${x}", null, null, false, true));
    }

    @Test
    void dmn() {
        assertThat(BlockMarker.dmn()).isEqualTo(new BlockMarker(null, "dmn", null, false, false));
    }

    @Test
    void userQuestion() {
        assertThat(BlockMarker.userQuestion()).isEqualTo(new BlockMarker(null, null, "user-question:", false, false));
    }

    @Test
    void externalTask() {
        assertThat(BlockMarker.externalTask()).isEqualTo(new BlockMarker(null, null, "user-question:", true, false));
    }
}
