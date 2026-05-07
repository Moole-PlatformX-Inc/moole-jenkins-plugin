package io.jenkins.plugins.moole.credentials;

import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.impl.BaseStandardCredentials;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.util.Secret;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;

/**
 * Moole API token credential. The token authenticates the user against the
 * Moole backend; the backend derives the user's organization from the token.
 */
public class MooleApiToken extends BaseStandardCredentials {

    private Secret secret;

    @DataBoundConstructor
    public MooleApiToken(CredentialsScope scope,
                         String id,
                         String description,
                         String secret) {
        super(scope == null ? CredentialsScope.GLOBAL : scope, id, description);
        this.secret = Secret.fromString(secret);
    }

    @NonNull
    public Secret getSecret() {
        return secret != null ? secret : Secret.fromString("");
    }

    @DataBoundSetter
    public void setSecret(String secret) {
        this.secret = Secret.fromString(secret);
    }

    @Extension
    public static class DescriptorImpl
            extends com.cloudbees.plugins.credentials.CredentialsDescriptor {

        @Override
        public String getDisplayName() {
            return "Moole API Token";
        }
    }
}