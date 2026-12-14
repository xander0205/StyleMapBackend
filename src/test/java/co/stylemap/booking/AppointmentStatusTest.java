package co.stylemap.booking;

import co.stylemap.booking.domain.AppointmentStatus;
import org.junit.jupiter.api.Test;

import static co.stylemap.booking.domain.AppointmentStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

class AppointmentStatusTest {

    @Test
    void validTransitions() {
        assertThat(HELD.canMoveTo(CONFIRMED)).isTrue();
        assertThat(HELD.canMoveTo(EXPIRED)).isTrue();
        assertThat(CONFIRMED.canMoveTo(CHECKED_IN)).isTrue();
        assertThat(CHECKED_IN.canMoveTo(IN_PROGRESS)).isTrue();
        assertThat(IN_PROGRESS.canMoveTo(COMPLETED)).isTrue();
        assertThat(CONFIRMED.canMoveTo(RESCHEDULED)).isTrue();
    }

    @Test
    void invalidTransitions() {
        assertThat(COMPLETED.canMoveTo(CANCELLED_BY_CUSTOMER)).isFalse();
        assertThat(HELD.canMoveTo(IN_PROGRESS)).isFalse();
        assertThat(IN_PROGRESS.canMoveTo(CANCELLED_BY_CUSTOMER)).isFalse();
        assertThat(CHECKED_IN.canMoveTo(CANCELLED_BY_CUSTOMER)).isFalse();
        assertThat(EXPIRED.canMoveTo(CONFIRMED)).isFalse();
        for (AppointmentStatus s : values()) {
            assertThat(s.canMoveTo(HELD)).isFalse();
        }
    }

    @Test
    void cancelledExpiredAndRescheduledReleaseTheSchedule() {
        assertThat(CANCELLED_BY_BUSINESS.occupiesSchedule()).isFalse();
        assertThat(EXPIRED.occupiesSchedule()).isFalse();
        assertThat(RESCHEDULED.occupiesSchedule()).isFalse();
        assertThat(CONFIRMED.occupiesSchedule()).isTrue();
        assertThat(NO_SHOW.occupiesSchedule()).isTrue();
    }
}
