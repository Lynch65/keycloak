package org.keycloak.tests.admin.model.workflow.unit;

import org.keycloak.tests.admin.model.workflow.AbstractWorkflowTest;
import org.keycloak.tests.admin.model.workflow.WorkflowsBlockingServerConfig;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

@KeycloakIntegrationTest(config = WorkflowsBlockingServerConfig.class)
@Disabled("Placeholder unit test class — email notification tests will be moved here")
public class EmailNotificationTest extends AbstractWorkflowTest {

    @Test
    public void placeholder() {
        // Email verification tests (e.g., findEmailByRecipient) will be moved here.
    }
}
