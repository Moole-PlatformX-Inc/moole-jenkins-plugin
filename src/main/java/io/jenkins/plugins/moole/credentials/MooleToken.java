package io.jenkins.plugins.moole.credentials;

import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.impl.BaseStandardCredentials;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.util.ListBoxModel;
import hudson.util.Secret;
import io.jenkins.plugins.moole.TokenType;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;

public class MooleToken extends BaseStandardCredentials {

    @DataBoundConstructor
    public MooleToken(CredentialsScope scope,
                      String id,
                      String description,
                      TokenType tokenType,
                      String secret) {
        super(scope == null ? CredentialsScope.GLOBAL : scope, id, description);
        this.tokenType = (tokenType == null) ? TokenType.PAT : tokenType;
        this.secret = Secret.fromString(secret);
    }

    private final TokenType tokenType;
    private Secret secret;

    public TokenType getTokenType() { return tokenType; }

    @NonNull
    public Secret getSecret() { return secret != null ? secret : Secret.fromString(""); }

    @DataBoundSetter
    public void setSecret(String secret) { this.secret = Secret.fromString(secret); }

    @Extension
    public static class DescriptorImpl extends com.cloudbees.plugins.credentials.CredentialsDescriptor {
        @Override public String getDisplayName() {
            return "Moole Token (PAT or Project Token)";
        }
        public ListBoxModel doFillTokenTypeItems() {
            ListBoxModel m = new ListBoxModel();
            m.add("PAT", TokenType.PAT.name());
            m.add("Project token", TokenType.PROJECT_TOKEN.name());
            return m;
        }
    }
}
