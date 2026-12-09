package com.faqplatform.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class AdminEntryControllerTest {

    private final AdminEntryController controller = new AdminEntryController();

    @Test
    void trailingSlashRedirectsToOneLevelDownToIndex() {
        ResponseEntity<Void> response = controller.entryWithSlash();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(response.getHeaders().getLocation()).hasToString("index.html");
    }

    @Test
    void entryWithoutSlashRedirectsToAdminDirectory() {
        ResponseEntity<Void> response = controller.entry();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(response.getHeaders().getLocation()).hasToString("admin/");
    }

    @Test
    void historyRouteForwardsToSpaIndex() {
        assertThat(controller.historyRoute()).isEqualTo("forward:/admin/index.html");
    }
}
