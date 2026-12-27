package com.ravi.wallet;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class PeriodTest {
    @Test void weekCrossesYear() {
        assertThat(Api.start(LocalDate.of(2025,1,1),"weekly")).isEqualTo("2024-12-30");
    }
    @Test void calendarBoundaries() {
        var leap=LocalDate.of(2024,2,29);
        assertThat(Api.start(leap,"monthly")).isEqualTo("2024-02-01");
        assertThat(Api.start(leap,"yearly")).isEqualTo("2024-01-01");
        assertThat(Api.start(LocalDate.of(2026,12,31),"quarterly")).isEqualTo("2026-10-01");
        assertThatThrownBy(()->Api.start(leap,"daily")).isInstanceOf(RuntimeException.class);
    }
}
