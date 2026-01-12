package org.keycloak.tests.admin.model.workflow.integration;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import jakarta.ws.rs.core.Response;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.WorkflowsResource;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.workflow.DeleteUserStepProviderFactory;
import org.keycloak.models.workflow.DisableUserStepProviderFactory;
import org.keycloak.models.workflow.NotifyUserStepProviderFactory;
import org.keycloak.models.workflow.RestartWorkflowStepProviderFactory;
import org.keycloak.models.workflow.SetUserAttributeStepProviderFactory;
import org.keycloak.models.workflow.Workflow;
import org.keycloak.models.workflow.WorkflowProvider;
import org.keycloak.models.workflow.WorkflowStateProvider;
import org.keycloak.models.workflow.WorkflowStateProvider.ScheduledStep;
import org.keycloak.models.workflow.WorkflowStep;
import org.keycloak.models.workflow.conditions.IdentityProviderWorkflowConditionFactory;
import org.keycloak.models.workflow.conditions.RoleWorkflowConditionFactory;
import org.keycloak.representations.workflows.WorkflowRepresentation;
import org.keycloak.representations.workflows.WorkflowStepRepresentation;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.mail.MailServer;
import org.keycloak.testframework.mail.annotations.InjectMailServer;
import org.keycloak.testframework.realm.ManagedUser;
import org.keycloak.testframework.realm.UserConfigBuilder;
import org.keycloak.testframework.remote.providers.runonserver.RunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.util.ApiUtil;
import org.keycloak.testframework.annotations.InjectUser;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.InjectKeycloakUrls;
import org.keycloak.testframework.server.KeycloakUrls;
import org.keycloak.testframework.annotations.InjectAdminClient;
import org.keycloak.admin.client.Keycloak;
import org.keycloak.tests.admin.model.workflow.WorkflowsBlockingServerConfig;
import org.keycloak.tests.admin.model.workflow.AbstractWorkflowTest;
// removed wrong import: org.keycloak.testsuite.util.ApiUtil
import org.keycloak.tests.utils.MailUtils;
import org.keycloak.models.workflow.ResourceType;
import org.keycloak.models.workflow.ResourceOperationType;
import org.keycloak.representations.idm.IdentityProviderRepresentation;
import org.keycloak.broker.oidc.KeycloakOIDCIdentityProviderFactory;
import org.keycloak.common.util.Time;
import org.junit.jupiter.api.Test;
import static org.keycloak.tests.admin.model.workflow.WorkflowTestUtils.findEmailByRecipient;
import static org.keycloak.tests.admin.model.workflow.WorkflowTestUtils.findEmailByRecipientContaining;
import static org.keycloak.tests.admin.model.workflow.WorkflowTestUtils.verifyEmailContent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

@KeycloakIntegrationTest(config = WorkflowsBlockingServerConfig.class)
public class WorkflowStepIntegrationTest extends AbstractWorkflowTest {

	@InjectUser(ref = "alice", config = DefaultUserConfig.class, lifecycle = LifeCycle.METHOD, realmRef = DEFAULT_REALM_NAME)
	private ManagedUser userAlice;

	@InjectMailServer
	private MailServer mailServer;

	@Test
	public void testUpdateWorkflowWithScheduledSteps() {
		WorkflowRepresentation expectedWorkflows = WorkflowRepresentation.withName("test-workflow")
				.withSteps(
						WorkflowStepRepresentation.create().of(NotifyUserStepProviderFactory.ID)
								.after(Duration.ofDays(5))
								.build(),
						WorkflowStepRepresentation.create().of(DisableUserStepProviderFactory.ID)
								.after(Duration.ofDays(10))
								.build()
				).build();

		WorkflowsResource workflows = managedRealm.admin().workflows();

		String workflowId;
		try (Response response = workflows.create(expectedWorkflows)) {
			assertThat(response.getStatus(), is(Response.Status.CREATED.getStatusCode()));
			workflowId = ApiUtil.getCreatedId(response);
		}

		// bind the workflow to a resource, so it schedules the first step
		managedRealm.admin().workflows().workflow(workflowId).activate(ResourceType.USERS.name(), userAlice.getId());

		// when a scheduled step exists, we cannot change the 'on' event, nor the number or order of steps. Individual step config can still be updated, except for the 'uses'.
		WorkflowRepresentation workflow = managedRealm.admin().workflows().workflow(workflowId).toRepresentation();
		workflow.setName("changed");
		workflow.setConditions(IdentityProviderWorkflowConditionFactory.ID + "(someidp)");
		workflow.getSteps().get(0).getConfig().putSingle("custom_message", "Your account will be disabled"); // modify one of the steps config

		managedRealm.admin().workflows().workflow(workflow.getId()).update(workflow).close();
		workflow = workflows.workflow(workflow.getId()).toRepresentation();
		assertThat(workflow.getName(), is("changed"));
		assertThat(workflow.getConditions(), is(IdentityProviderWorkflowConditionFactory.ID + "(someidp)"));
		assertThat(workflow.getSteps().get(0).getConfig().getFirst("custom_message"), is("Your account will be disabled"));

		// now let's try to update the 'on' event - should fail
		workflow.setOn("user-logged-in");
		try (Response response = workflows.workflow(workflow.getId()).update(workflow)) {
			assertThat(response.getStatus(), is(Response.Status.BAD_REQUEST.getStatusCode()));
		}

		// restore the 'on' value, but try removing a step
		workflow.setOn(null);
		WorkflowStepRepresentation removedStep = workflow.getSteps().remove(1); // remove disable step
		try (Response response = workflows.workflow(workflow.getId()).update(workflow)) {
			assertThat(response.getStatus(), is(Response.Status.BAD_REQUEST.getStatusCode()));
		}

		// restore the step, but invert the order of the steps
		workflow.getSteps().add(0, removedStep);
		try (Response response = workflows.workflow(workflow.getId()).update(workflow)) {
			assertThat(response.getStatus(), is(Response.Status.BAD_REQUEST.getStatusCode()));
		}

		// restore the original order, but try changing the 'uses' of one step (i.e. replace it with something else)
		workflow.getSteps().remove(0); // this will put notify back as the first step.
		WorkflowStepRepresentation newStep = WorkflowStepRepresentation.create().of(DeleteUserStepProviderFactory.ID)
				.after(Duration.ofDays(10))
				.build();
		workflow.getSteps().add(newStep); // we've added a delete step in the place of the disable step, with same config
		try (Response response = workflows.workflow(workflow.getId()).update(workflow)) {
			assertThat(response.getStatus(), is(Response.Status.BAD_REQUEST.getStatusCode()));
		}
	}

	@Test
	public void testUpdateWorkflowConditionsCancelsExecutionForAffectedResources() {
		WorkflowRepresentation expectedWorkflows = WorkflowRepresentation.withName("test-workflow")
				.withSteps(
						WorkflowStepRepresentation.create().of(DisableUserStepProviderFactory.ID)
								.after(Duration.ofDays(5))
								.build()
				).build();

		WorkflowsResource workflows = managedRealm.admin().workflows();

		String workflowId;
		try (Response response = workflows.create(expectedWorkflows)) {
			assertThat(response.getStatus(), is(Response.Status.CREATED.getStatusCode()));
			workflowId = ApiUtil.getCreatedId(response);
		}

		// bind the workflow to a resource, so it schedules the first step
		managedRealm.admin().workflows().workflow(workflowId).activate(ResourceType.USERS.name(), userAlice.getId());

		// check step has been scheduled for the user
		List<WorkflowRepresentation> scheduledSteps = managedRealm.admin().workflows().getScheduledWorkflows(userAlice.getId());
		assertThat("A step should have been scheduled for the user " + userAlice.getUsername(), scheduledSteps, hasSize(1));

		// now update the workflow to add a condition that will make the user no longer eligible
		WorkflowRepresentation workflow = managedRealm.admin().workflows().workflow(workflowId).toRepresentation();
		workflow.setConditions(RoleWorkflowConditionFactory.ID + "(realm-management/realm-admin)");
		managedRealm.admin().workflows().workflow(workflowId).update(workflow).close();

		// simulate running the step - user should no longer be eligible, so the step should be cancelled
		runScheduledSteps(Duration.ofDays(6));

		// check the user is still enabled and no scheduled steps exist
		scheduledSteps = managedRealm.admin().workflows().getScheduledWorkflows(userAlice.getId());
		assertThat(scheduledSteps, empty());

	}

	@Test
	public void testWorkflowDoesNotFallThroughStepsInSingleRun() {
		managedRealm.admin().workflows().create(WorkflowRepresentation.withName("myworkflow")
				.onEvent(ResourceOperationType.USER_ADDED.toString())
				.withSteps(
						WorkflowStepRepresentation.create().of(NotifyUserStepProviderFactory.ID)
								.after(Duration.ofDays(5))
								.build(),
						WorkflowStepRepresentation.create().of(DisableUserStepProviderFactory.ID)
								.after(Duration.ofDays(10))
								.build()
				).build()).close();

		// create a new user - should bind the user to the workflow and setup the first step
		managedRealm.admin().users().create(UserConfigBuilder.create().username("testuser").email("testuser@example.com").build()).close();

		runOnServer.run((RunOnServer) session -> {
			RealmModel realm = session.getContext().getRealm();
			WorkflowProvider provider = session.getProvider(WorkflowProvider.class);
			UserModel user = session.users().getUserByUsername(realm, "testuser");

			List<Workflow> registeredWorkflows = provider.getWorkflows().toList();
			assertEquals(1, registeredWorkflows.size());

			Workflow workflow = registeredWorkflows.get(0);
			List<WorkflowStep> steps = workflow.getSteps().toList();
			assertEquals(2, steps.size());
			WorkflowStep notifyStep = steps.get(0);

			WorkflowStateProvider stateProvider = session.getProvider(WorkflowStateProvider.class);
			ScheduledStep scheduledStep = stateProvider.getScheduledStep(workflow.getId(), user.getId());
			assertNotNull(scheduledStep, "A step should have been scheduled for the user " + user.getUsername());
			assertEquals(notifyStep.getId(), scheduledStep.stepId());
		});

		// Simulate the user being 12 days old, making them eligible for both steps' time conditions.
		runScheduledSteps(Duration.ofDays(12));

		runOnServer.run((RunOnServer) session -> {
			RealmModel realm = session.getContext().getRealm();
			WorkflowProvider provider = session.getProvider(WorkflowProvider.class);
			UserModel user = session.users().getUserByUsername(realm, "testuser");

			try {
				user = session.users().getUserById(realm, user.getId());
				WorkflowStateProvider stateProvider = session.getProvider(WorkflowStateProvider.class);
				List<Workflow> registeredWorkflows = provider.getWorkflows().toList();
				assertEquals(1, registeredWorkflows.size());

				Workflow workflow = registeredWorkflows.get(0);
				// Verify that the next step was scheduled for the user
				WorkflowStep disableStep = workflow.getSteps().toList().get(1);
				ScheduledStep scheduledStep = stateProvider.getScheduledStep(workflow.getId(), user.getId());
				assertNotNull(scheduledStep, "A step should have been scheduled for the user " + user.getUsername());
				assertEquals(disableStep.getId(), scheduledStep.stepId(), "The second step should have been scheduled");
			} finally {
				Time.setOffset(0);
			}
		});

		// Verify that the first step (notify) was executed by checking email was sent
		MimeMessage testUserMessage = findEmailByRecipient(mailServer, "testuser@example.com");
		assertNotNull(testUserMessage, "The first step (notify) should have sent an email.");

		mailServer.runCleanup();
	}

	@Test
	public void testAssignWorkflowToExistingResources() {
		// create some realm users
		for (int i = 0; i < 10; i++) {
			managedRealm.admin().users().create(UserConfigBuilder.create().username("user-" + i).build()).close();
		}

		// create some users associated with a federated identity
		for (int i = 0; i < 10; i++) {
			managedRealm.admin().users().create(UserConfigBuilder.create().username("idp-user-" + i)
					.federatedLink("someidp", UUID.randomUUID().toString(), "idp-user-" + i).build()).close();
		}

		IdentityProviderRepresentation idp = new IdentityProviderRepresentation();
		idp.setAlias("someidp");
		idp.setProviderId(KeycloakOIDCIdentityProviderFactory.PROVIDER_ID);
		idp.setEnabled(true);
		managedRealm.admin().identityProviders().create(idp).close();

		managedRealm.admin().workflows().create(WorkflowRepresentation.withName("myworkflow")
				.onEvent(ResourceOperationType.USER_FEDERATED_IDENTITY_ADDED.name())
				.onCondition(IdentityProviderWorkflowConditionFactory.ID + "(someidp)")
				.withSteps(
						WorkflowStepRepresentation.create().of(NotifyUserStepProviderFactory.ID)
								.after(Duration.ofDays(5))
								.build(),
						WorkflowStepRepresentation.create().of(DisableUserStepProviderFactory.ID)
								.after(Duration.ofDays(10))
								.build()
				).build()).close();

		// now with the workflow in place, let's create a couple more idp users - these will be attached to the workflow on
		// creation.
		for (int i = 0; i < 3; i++) {
			managedRealm.admin().users().create(UserConfigBuilder.create().username("new-idp-user-" + i)
					.federatedLink("someidp", UUID.randomUUID().toString(), "new-idp-user-" + i).build()).close();
		}

		// new realm users created after the workflow - these should not be attached to the workflow because they are not idp users.
		for (int i = 0; i < 3; i++) {
			managedRealm.admin().users().create(UserConfigBuilder.create().username("new-user-" + i).build()).close();
		}

		runOnServer.run((RunOnServer) session -> {
			RealmModel realm = session.getContext().getRealm();
			WorkflowProvider provider = session.getProvider(WorkflowProvider.class);
			List<Workflow> registeredWorkflows = provider.getWorkflows().toList();
			assertEquals(1, registeredWorkflows.size());
			Workflow workflow = registeredWorkflows.get(0);

			List<WorkflowStep> steps = workflow.getSteps().toList();
			assertEquals(2, steps.size());
			WorkflowStep notifyStep = steps.get(0);

			// check no workflows are yet attached to the previous users, only to the ones created after the workflow was in place
			WorkflowStateProvider stateProvider = session.getKeycloakSessionFactory().getProviderFactory(WorkflowStateProvider.class).create(session);
			List<ScheduledStep> scheduledSteps = stateProvider.getScheduledStepsByWorkflow(workflow).toList();
			assertEquals(3, scheduledSteps.size());
			scheduledSteps.forEach(scheduledStep -> {
				assertEquals(notifyStep.getId(), scheduledStep.stepId());
				UserModel user = session.users().getUserById(realm, scheduledStep.resourceId());
				assertNotNull(user);
				assertTrue(user.getUsername().startsWith("new-idp-user-"));
			});
		});

		// let's run the schedule steps for the new users so they transition to the next one.
		runScheduledSteps(Duration.ofDays(6));


		runOnServer.run((RunOnServer) session -> {
			RealmModel realm = session.getContext().getRealm();
			// check the same users are now scheduled to run the second step.
			WorkflowProvider provider = session.getProvider(WorkflowProvider.class);
			List<Workflow> registeredWorkflows = provider.getWorkflows().toList();
			assertEquals(1, registeredWorkflows.size());
			Workflow workflow = registeredWorkflows.get(0);
			WorkflowStep disableStep = workflow.getSteps().toList().get(1);
			WorkflowStateProvider stateProvider = session.getKeycloakSessionFactory().getProviderFactory(WorkflowStateProvider.class).create(session);
			List<ScheduledStep> scheduledSteps = stateProvider.getScheduledStepsByWorkflow(workflow).toList();
			assertEquals(3, scheduledSteps.size());
			scheduledSteps.forEach(scheduledStep -> {
				assertEquals(disableStep.getId(), scheduledStep.stepId());
				UserModel user = session.users().getUserById(realm, scheduledStep.resourceId());
				assertNotNull(user);
				assertTrue(user.getUsername().startsWith("new-idp-user-"));
			});
		});
		runOnServer.run((RunOnServer) session -> {
			// check the same users are now scheduled to run the second step.
			WorkflowProvider provider = session.getProvider(WorkflowProvider.class);
			List<Workflow> registeredWorkflows = provider.getWorkflows().toList();
			assertEquals(1, registeredWorkflows.size());
			Workflow workflow = registeredWorkflows.get(0);
			// activate the workflow for all eligible users - i.e. only users from the same idp who are not yet assigned to the workflow.
			provider.activateForAllEligibleResources(workflow);
		});
		runOnServer.run((RunOnServer) session -> {
			RealmModel realm = session.getContext().getRealm();
			// check the same users are now scheduled to run the second step.
			WorkflowProvider provider = session.getProvider(WorkflowProvider.class);
			List<Workflow> registeredWorkflows = provider.getWorkflows().toList();
			assertEquals(1, registeredWorkflows.size());
			Workflow workflow = registeredWorkflows.get(0);
			// check workflow was correctly assigned to the old users, not affecting users already associated with the workflow.
			WorkflowStateProvider stateProvider = session.getProvider(WorkflowStateProvider.class);
			List<ScheduledStep> scheduledSteps = stateProvider.getScheduledStepsByWorkflow(workflow).toList();
			assertEquals(13, scheduledSteps.size());

			List<WorkflowStep> steps = workflow.getSteps().toList();
			assertEquals(2, steps.size());
			WorkflowStep notifyStep = steps.get(0);
			List<ScheduledStep> scheduledToNotify = scheduledSteps.stream()
					.filter(step -> notifyStep.getId().equals(step.stepId())).toList();
			assertEquals(10, scheduledToNotify.size());
			scheduledToNotify.forEach(scheduledStep -> {
				UserModel user = session.users().getUserById(realm, scheduledStep.resourceId());
				assertNotNull(user);
				assertTrue(user.getUsername().startsWith("idp-user-"));
			});

			WorkflowStep disableStep = workflow.getSteps().toList().get(1);
			List<ScheduledStep> scheduledToDisable = scheduledSteps.stream()
					.filter(step -> disableStep.getId().equals(step.stepId())).toList();
			assertEquals(3, scheduledToDisable.size());
			scheduledToDisable.forEach(scheduledStep -> {
				UserModel user = session.users().getUserById(realm, scheduledStep.resourceId());
				assertNotNull(user);
				assertTrue(user.getUsername().startsWith("new-idp-user-"));
			});
		});
	}

	@Test
	public void testDisableWorkflow() {
		// create a test workflow
		String workflowId;
		try (Response response = managedRealm.admin().workflows().create(WorkflowRepresentation.withName("test-workflow")
				.onEvent(ResourceOperationType.USER_ADDED.toString())
				.withSteps(
						WorkflowStepRepresentation.create().of(NotifyUserStepProviderFactory.ID)
								.after(Duration.ofDays(5))
								.build(),
						WorkflowStepRepresentation.create().of(DisableUserStepProviderFactory.ID)
								.after(Duration.ofDays(5))
								.build()
				).build())) {
			workflowId = ApiUtil.getCreatedId(response);
		}

		WorkflowsResource workflows = managedRealm.admin().workflows();
		List<WorkflowRepresentation> actualWorkflows = workflows.list();
		assertThat(actualWorkflows, hasSize(1));
		WorkflowRepresentation workflow = actualWorkflows.get(0);
		assertThat(workflow.getName(), is("test-workflow"));

		// create a new user - should bind the user to the workflow and setup the first step
		managedRealm.admin().users().create(UserConfigBuilder.create().username("testuser").email("testuser@example.com").build()).close();

		// Advance time so the user is eligible for the first step, then run the scheduled steps so they transition to the next one.
		runScheduledSteps(Duration.ofDays(6));

		runOnServer.run((RunOnServer) session -> {
			RealmModel realm = session.getContext().getRealm();
			UserModel user = session.users().getUserByUsername(realm, "testuser");
			assertTrue(user.isEnabled(), "The second step (disable) should NOT have run.");
		});

		// Verify that the first step (notify) was executed by checking email was sent
		MimeMessage testUserMessage = findEmailByRecipient(mailServer, "testuser@example.com");
		assertNotNull(testUserMessage, "The first step (notify) should have sent an email.");

		mailServer.runCleanup();

		// disable the workflow - scheduled steps should be paused and workflow should not activate for new users
		workflow.setEnabled(false);
		managedRealm.admin().workflows().workflow(workflowId).update(workflow).close();

		// create another user - should NOT bind the user to the workflow as it is disabled
		managedRealm.admin().users().create(UserConfigBuilder.create().username("anotheruser").build()).close();

		// Advance time so the first user would be eligible for the second step, then run the scheduled steps.
		runScheduledSteps(Duration.ofDays(12));

		runOnServer.run((RunOnServer) session -> {
			RealmModel realm = session.getContext().getRealm();
			WorkflowProvider provider = session.getProvider(WorkflowProvider.class);

			List<Workflow> registeredWorkflow = provider.getWorkflows().toList();
			assertEquals(1, registeredWorkflow.size());
			WorkflowStateProvider stateProvider = session.getKeycloakSessionFactory().getProviderFactory(WorkflowStateProvider.class).create(session);
			List<ScheduledStep> scheduledSteps = stateProvider.getScheduledStepsByWorkflow(registeredWorkflow.get(0)).toList();

			// verify that there's only one scheduled step, for the first user
			assertEquals(1, scheduledSteps.size());
			UserModel scheduledStepUser = session.users().getUserById(realm, scheduledSteps.get(0).resourceId());
			assertNotNull(scheduledStepUser);
			assertTrue(scheduledStepUser.getUsername().startsWith("testuser"));

			UserModel user = session.users().getUserByUsername(realm, "testuser");
			// Verify that the step was NOT executed as the workflow is disabled.
			assertTrue(user.isEnabled(), "The second step (disable) should NOT have run as the workflow is disabled.");
		});

		// re-enable the workflow - scheduled steps should resume and new users should be bound to the workflow
		workflow.getConfig().putSingle("enabled", "true");
		managedRealm.admin().workflows().workflow(workflowId).update(workflow).close();

		// create a third user - should bind the user to the workflow as it is enabled again
		managedRealm.admin().users().create(UserConfigBuilder.create().username("thirduser").email("thirduser@example.com").build()).close();

		// Advance time so the first user would be eligible for the second step, and third user would be eligible for the first step, then run the scheduled steps.
		runScheduledSteps(Duration.ofDays(12));

		runOnServer.run((RunOnServer) session -> {
			RealmModel realm = session.getContext().getRealm();
			UserModel user = session.users().getUserByUsername(realm, "testuser");
			// Verify that the step was executed as the workflow was re-enabled.
			assertFalse(user.isEnabled(), "The second step (disable) should have run as the workflow was re-enabled.");

			// Verify that the third user was bound to the workflow
			user = session.users().getUserByUsername(realm, "thirduser");
			assertTrue(user.isEnabled(), "The second step (disable) should NOT have run");
		});

		// Verify that the first step (notify) was executed by checking email was sent
		testUserMessage = findEmailByRecipient(mailServer, "thirduser@example.com");
		assertNotNull(testUserMessage, "The first step (notify) should have sent an email.");

		mailServer.runCleanup();
	}

	@Test
	public void testRecurringWorkflow() {
		managedRealm.admin().workflows().create(WorkflowRepresentation.withName("myworkflow")
				.onEvent(ResourceOperationType.USER_ADDED.toString())
				.withSteps(
						WorkflowStepRepresentation.create().of(NotifyUserStepProviderFactory.ID)
								.after(Duration.ofDays(5))
								.build(),
						WorkflowStepRepresentation.create().of(RestartWorkflowStepProviderFactory.ID)
								.build()
				).build()).close();

		// create a new user - should bind the user to the workflow and setup the only step in the workflow
		managedRealm.admin().users().create(UserConfigBuilder.create().username("testuser").email("testuser@example.com").build()).close();

		runScheduledSteps(Duration.ofDays(6));

		runOnServer.run((RunOnServer) session -> {
			RealmModel realm = session.getContext().getRealm();
			WorkflowProvider provider = session.getProvider(WorkflowProvider.class);

			UserModel user = session.users().getUserByUsername(realm, "testuser");
			Workflow workflow = provider.getWorkflows().toList().get(0);
			WorkflowStep step = workflow.getSteps().toList().get(0);

			// Verify that the step was scheduled again for the user
			WorkflowStateProvider stateProvider = session.getProvider(WorkflowStateProvider.class);
			ScheduledStep scheduledStep = stateProvider.getScheduledStep(workflow.getId(), user.getId());
			assertNotNull(scheduledStep);
			assertEquals(step.getId(), scheduledStep.stepId());
		});
	}

	private static class DefaultUserConfig implements org.keycloak.testframework.realm.UserConfig {

		@Override
		public UserConfigBuilder configure(UserConfigBuilder user) {
			user.username("alice");
			user.password("alice");
			user.name("alice", "alice");
			user.email("master-admin@email.org");
			return user;
		}
	}
}
