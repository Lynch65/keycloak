package org.keycloak.tests.admin.model.workflow.integration;

import static org.junit.jupiter.api.Assertions.*;
import static org.keycloak.tests.admin.model.workflow.WorkflowTestUtils.findEmailByRecipient;
import static org.keycloak.tests.admin.model.workflow.WorkflowTestUtils.findEmailByRecipientContaining;
import static org.keycloak.tests.admin.model.workflow.WorkflowTestUtils.verifyEmailContent;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;

import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Disabled;
import org.keycloak.common.util.Time;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.workflow.DeleteUserStepProviderFactory;
import org.keycloak.models.workflow.DisableUserStepProviderFactory;
import org.keycloak.models.workflow.NotifyUserStepProviderFactory;
import org.keycloak.models.workflow.WorkflowStateProvider;
import org.keycloak.models.workflow.WorkflowStateProvider.ScheduledStep;
import org.keycloak.models.workflow.WorkflowProvider;
import org.keycloak.models.workflow.ResourceOperationType;
import org.keycloak.representations.workflows.WorkflowRepresentation;
import org.keycloak.representations.workflows.WorkflowStepRepresentation;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.mail.MailServer;
import org.keycloak.testframework.mail.annotations.InjectMailServer;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.realm.UserConfigBuilder;
import org.keycloak.testframework.remote.providers.runonserver.RunOnServer;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.tests.admin.model.workflow.WorkflowsBlockingServerConfig;

@KeycloakIntegrationTest(config = WorkflowsBlockingServerConfig.class)
public class EmailNotificationIntegrationTest {

    @InjectRunOnServer(permittedPackages = {"org.keycloak.tests", "org.hamcrest"})
    RunOnServerClient runOnServer;

    @InjectRealm(lifecycle = LifeCycle.METHOD)
    ManagedRealm managedRealm;

    @InjectMailServer
    MailServer mailServer;

    @Test
    public void testNotifyUserStepSendsEmailWithDefaultDisableMessage() {
        managedRealm.admin().workflows().create(WorkflowRepresentation.withName("myworkflow")
            .onEvent(ResourceOperationType.USER_ADDED.toString())
            .withSteps(
                        WorkflowStepRepresentation.create().of(NotifyUserStepProviderFactory.ID)
                                .after(Duration.ofDays(7))
                                .withConfig("reason", "inactivity").build(),
                        WorkflowStepRepresentation.create().of(DisableUserStepProviderFactory.ID)
                                .after(Duration.ofDays(3)).build()
                ).build()).close();

        managedRealm.admin().users().create(
                UserConfigBuilder.create().username("testuser").email("test@example.com").name("John", "").build()
        ).close();

        runOnServer.run((RunOnServer) session -> {
            try {
                Time.setOffset(Math.toIntExact(Duration.ofDays(7).toSeconds()));
                session.getProvider(WorkflowProvider.class).runScheduledSteps();
            } finally {
                Time.setOffset(0);
            }
        });

        MimeMessage msg = findEmailByRecipient(mailServer, "test@example.com");
        assertNotNull(msg, "No email found for test@example.com");
        verifyEmailContent(msg, "test@example.com", "Disable", "John", "3", "inactivity");

        mailServer.runCleanup();
    }

    @Test
    public void testNotifyUserStepSendsEmailWithDefaultDeleteMessage() {
        managedRealm.admin().workflows().create(WorkflowRepresentation.withName("myworkflow")
            .onEvent(ResourceOperationType.USER_ADDED.toString())
            .withSteps(
                        WorkflowStepRepresentation.create().of(NotifyUserStepProviderFactory.ID)
                                .after(Duration.ofDays(15))
                                .withConfig("reason", "inactivity").build(),
                        WorkflowStepRepresentation.create().of(DeleteUserStepProviderFactory.ID)
                                .after(Duration.ofDays(15)).build()
                ).build()).close();

        managedRealm.admin().users().create(
                UserConfigBuilder.create().username("testuser2").email("test2@example.com").name("Jane", "").build()
        ).close();

        runOnServer.run((RunOnServer) session -> {
            try {
                Time.setOffset(Math.toIntExact(Duration.ofDays(15).toSeconds()));
                session.getProvider(WorkflowProvider.class).runScheduledSteps();
            } finally {
                Time.setOffset(0);
            }
        });

        MimeMessage msg = findEmailByRecipient(mailServer, "test2@example.com");
        assertNotNull(msg, "No email found for test2@example.com");
        verifyEmailContent(msg, "test2@example.com", "Deletion", "Jane", "15", "inactivity",
                "permanently deleted");

        mailServer.runCleanup();
    }

    @Test
    public void testNotifyUserStepWithCustomMessageOverride() {
        managedRealm.admin().workflows().create(WorkflowRepresentation.withName("myworkflow")
            .onEvent(ResourceOperationType.USER_ADDED.toString())
            .withSteps(
                        WorkflowStepRepresentation.create().of(NotifyUserStepProviderFactory.ID)
                                .after(Duration.ofDays(5))
                                .withConfig("reason", "compliance requirement")
                                .withConfig("custom_message",
                                        "Your account requires immediate attention due to new compliance policies.")
                                .withConfig("custom_subject_key", "customComplianceSubject")
                                .build(),
                        WorkflowStepRepresentation.create().of(DisableUserStepProviderFactory.ID)
                                .after(Duration.ofDays(7)).build()
                ).build()).close();

        managedRealm.admin().users().create(
                UserConfigBuilder.create().username("testuser3").email("test3@example.com").name("Bob", "").build()
        ).close();

        runOnServer.run((RunOnServer) session -> {
            try {
                Time.setOffset(Math.toIntExact(Duration.ofDays(5).toSeconds()));
                session.getProvider(WorkflowProvider.class).runScheduledSteps();
            } finally {
                Time.setOffset(0);
            }
        });

        MimeMessage msg = findEmailByRecipient(mailServer, "test3@example.com");
        assertNotNull(msg, "No email found for test3@example.com");
        verifyEmailContent(msg, "test3@example.com", "",
                "Bob", "2", "immediate attention due to new compliance policies");

        mailServer.runCleanup();
    }

    @Test
    public void testNotifyUserStepSkipsUsersWithoutEmailButLogsWarning() {
        managedRealm.admin().workflows().create(WorkflowRepresentation.withName("myworkflow")
            .onEvent(ResourceOperationType.USER_ADDED.toString())
                .withSteps(
                        WorkflowStepRepresentation.create().of(NotifyUserStepProviderFactory.ID)
                                .after(Duration.ofDays(5)).build(),
                        WorkflowStepRepresentation.create().of(DisableUserStepProviderFactory.ID)
                                .after(Duration.ofDays(10)).build()
                ).build()).close();

        managedRealm.admin().users().create(
                UserConfigBuilder.create().username("testuser4").name("NoEmail", "").build()
        ).close();

        runOnServer.run((RunOnServer) session -> {
            RealmModel realm = session.getContext().getRealm();
            try {
                Time.setOffset(Math.toIntExact(Duration.ofDays(5).toSeconds()));
                session.getProvider(WorkflowProvider.class).runScheduledSteps();

                UserModel user = session.users().getUserByUsername(realm, "testuser4");
                WorkflowStateProvider stateProvider = session.getProvider(WorkflowStateProvider.class);
                List<ScheduledStep> scheduledSteps = stateProvider.getScheduledStepsByResource(user.getId()).toList();
                assertEquals(1, scheduledSteps.size());
            } finally {
                Time.setOffset(0);
            }
        });

        MimeMessage msg = findEmailByRecipientContaining(mailServer, "testuser4");
        assertNull(msg, "No email should be sent to user without email address");
    }

    @Test
    public void testCompleteUserLifecycleWithMultipleNotifications() {
        // Create workflow: just disable at 30 days with one notification before
        managedRealm.admin().workflows().create(WorkflowRepresentation.withName("myworkflow")
            .onEvent(ResourceOperationType.USER_ADDED.toString())
                .withSteps(
                        WorkflowStepRepresentation.create().of(NotifyUserStepProviderFactory.ID)
                                .after(Duration.ofDays(15))
                                .withConfig("reason", "inactivity")
                                .build(),
                        WorkflowStepRepresentation.create().of(DisableUserStepProviderFactory.ID)
                                .after(Duration.ofDays(15)).build()
                ).build()).close();

        managedRealm.admin().users().create(
                UserConfigBuilder.create().username("testuser5").email("testuser5@example.com").name("TestUser5", "").build()
        ).close();

        // Day 15: First notification - this should run the notify step and schedule the disable step
        runOnServer.run((RunOnServer) session -> {
            try {
                Time.setOffset(Math.toIntExact(Duration.ofDays(15).toSeconds()));
                session.getProvider(WorkflowProvider.class).runScheduledSteps();
            } finally {
                Time.setOffset(0);
            }
        });

        runOnServer.run(session -> {
            RealmModel realm = session.getContext().getRealm();
            UserModel user = session.users().getUserByUsername(realm, "testuser5");
            // Check that user is still enabled after notification
            user = session.users().getUserById(realm, user.getId());
            assertTrue(user.isEnabled(), "User should still be enabled after notification");
        });

        // Day 30 + 15 minutes: Disable user - run 15 minutes after the scheduled time to ensure it's due
        runOnServer.run((RunOnServer) session -> {
            try {
                Time.setOffset(Math.toIntExact(Duration.ofDays(30).plus(Duration.ofMinutes(15)).toSeconds()));
                session.getProvider(WorkflowProvider.class).runScheduledSteps();
            } finally {
                Time.setOffset(0);
            }
        });

        runOnServer.run(session -> {
            RealmModel realm = session.getContext().getRealm();
            UserModel user = session.users().getUserByUsername(realm, "testuser5");
            // Verify user is disabled
            user = session.users().getUserById(realm, user.getId());
            assertNotNull(user, "User should still exist after disable");
            assertFalse(user.isEnabled(), "User should be disabled");
        });

        // Verify notification was sent
        MimeMessage testUserMessage = findEmailByRecipient(mailServer, "testuser5@example.com");
        assertNotNull(testUserMessage, "No email found for testuser5@example.com");
        verifyEmailContent(testUserMessage, "testuser5@example.com", "Disable", "TestUser5", "15", "inactivity");

        mailServer.runCleanup();
    }
}
