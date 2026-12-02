package com.github.stormino.api.v1;

import com.github.stormino.service.notify.NotificationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import static com.github.stormino.api.v1.WatchlistController.USER_HEADER;
import static com.github.stormino.api.v1.WatchlistController.userOf;

@RestController
@RequiredArgsConstructor
@Tag(name = "Notifications", description = "Push notifications through ntfy, per user")
public class NotificationsController {

    private final NotificationService notifications;

    @Operation(summary = "The current user's notification settings",
            description = "The first time, a random ntfy topic is made for the user (notifications start off).")
    @GetMapping("/api/v1/notifications")
    public NotificationService.Settings notificationSettings(@Parameter(hidden = true) @RequestHeader(value = USER_HEADER, required = false) String user) {
        return notifications.settings(userOf(user));
    }

    @Operation(summary = "Turn notifications on or off, pick what to hear about, set quiet hours")
    @PutMapping("/api/v1/notifications")
    public NotificationService.Settings updateNotificationSettings(@Parameter(hidden = true) @RequestHeader(value = USER_HEADER, required = false) String user,
                                                                   @RequestBody NotificationService.Update req) {
        return notifications.update(userOf(user), req);
    }

    @Operation(summary = "Get a new ntfy topic (the old one stops receiving)")
    @PostMapping("/api/v1/notifications/topic")
    public NotificationService.Settings newNotificationTopic(@Parameter(hidden = true) @RequestHeader(value = USER_HEADER, required = false) String user) {
        return notifications.changeTopic(userOf(user));
    }

    @Operation(summary = "Send a test notification now")
    @PostMapping("/api/v1/notifications/test")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void testNotification(@Parameter(hidden = true) @RequestHeader(value = USER_HEADER, required = false) String user) {
        notifications.test(userOf(user));
    }
}
