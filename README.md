# Moole Security

Scans the code in a Jenkins job's workspace with [Moole Security](https://moole.ai):

- **SCA**: known vulnerabilities in open-source dependencies
- **SAST**: issues in your own source code
- **IaC**: misconfigurations in infrastructure-as-code files

Results appear in the build log, with a link to the full report in the Moole dashboard. The build can fail when findings reach a severity you choose.

> **Note:** The build step uploads the job's workspace (your source code), along with the repository URL, branch and commit, to Moole for scanning. Make sure that is acceptable for the code you scan.
>
> `.git`, build output and dependency folders (`target`, `build`, `node_modules`, `vendor`, `.venv`, …), IDE folders, symbolic links, and `*.log` / `*.tmp` files are left out. The compressed upload is limited to about 245 MB.

## Requirements

- Jenkins 2.568.3 or newer, running on Java 21 or newer
- A Moole account
- The Jenkins controller needs outbound HTTPS access to Moole, either directly or through the proxy set under **Manage Jenkins → System → HTTP Proxy Configuration**

## Setup

### 1. Install the plugin

1. Go to **Manage Jenkins → Plugins → Available plugins**.
2. Search for **Moole Security**, select it, and click **Install**.

The Git and Credentials plugins it needs are installed automatically.

To install a `.hpi` file by hand instead, go to **Manage Jenkins → Plugins → Advanced settings**. Under **Deploy Plugin**, choose the file and click **Deploy**.

### 2. Create a Moole personal access token

1. Sign in to the Moole dashboard.
2. Open **Settings → Access Tokens**.
3. Generate a token with **scanner** access, and copy it.

See [moole.ai/docs/access-tokens](https://moole.ai/docs/access-tokens) for details.

### 3. Add the token to Jenkins

1. Go to **Manage Jenkins → Credentials → System → Global credentials (unrestricted) → Add Credentials**.
2. Set **Kind** to **Moole API Token**.
3. Paste the token into **API token**.
4. Optionally, set an **ID** such as `moole-token`. Pipelines use it to refer to the token.
5. Add a **Description**, then click **Create**.

### 4. Add your GitHub credentials

Jenkins needs these to check out your repository. Skip this step if the repository is public.

1. In GitHub, create a personal access token with read access to the repository's contents.
2. In Jenkins, go to **Manage Jenkins → Credentials → System → Global credentials (unrestricted) → Add Credentials**.
3. Set **Kind** to **Username with password**.
4. Enter your GitHub username as **Username**, and the GitHub token as **Password**.
5. Optionally, set an **ID** such as `github-creds`, then click **Create**.

### 5. Set up the job

#### Freestyle job

1. Click **New Item**, enter a name, choose **Freestyle project**, and click **OK**.
2. Under **Source Code Management**, choose **Git**. Enter the repository URL, select your GitHub credentials, and set the branch to build (for example `*/main`).
3. Under **Build Steps**, click **Add build step → Invoke Moole Security task**, and fill in:
   - **API token**: the Moole token you added
   - **Project** and **Environment**: loaded from your Moole account after you pick the token
   - **When issues are found**: let the build continue, or fail it
   - **Severity thresholds** for SCA, SAST and IaC
4. Click **Save**.

#### Pipeline job

```groovy
pipeline {
  agent any
  stages {
    stage('Checkout') {
      steps {
        git url: 'https://github.com/<org>/<repo>.git', branch: 'main', credentialsId: 'github-creds'
      }
    }
    stage('Moole scan') {
      steps {
        mooleScan credentialsId: 'moole-token',
                  projectId: '<project id>',
                  environment: '<environment id>',
                  onIssuesFound: 'FAIL',
                  scaSeverityThreshold: 'high',
                  sastSeverityThreshold: 'high',
                  iacSeverityThreshold: 'off'
      }
    }
  }
}
```

To get the `mooleScan` line with your project and environment IDs filled in, open **Pipeline Syntax** in the job and pick `mooleScan`. It shows the same dropdowns as the Freestyle step.

### 6. Run a build

1. Click **Build Now**.
2. Open the build and click **Console Output**. You'll see:
   - the SCA, SAST and IaC results as they finish
   - whether any threshold was met
   - an **Open full report** link to the results in the Moole dashboard

## Settings

| Setting | Pipeline parameter | Default | Values |
|---|---|---|---|
| API token | `credentialsId` | (required) | ID of a Moole API Token credential |
| Project | `projectId` | (required) | Moole project ID |
| Environment | `environment` | `DEV` | Moole environment ID |
| When issues are found | `onIssuesFound` | `CONTINUE` | `CONTINUE` or `FAIL` |
| SCA severity threshold | `scaSeverityThreshold` | `high` | `low`, `medium`, `high`, `critical` |
| SAST severity threshold | `sastSeverityThreshold` | `high` | `low`, `medium`, `high`, `critical` |
| IaC severity threshold | `iacSeverityThreshold` | `off` | `off`, `low`, `medium`, `high`, `critical` |
| Fail the build if errors occur | `failBuildOnErrors` | `true` | `true` or `false` |
| Colored console output | `colorOutput` | `false` | `true` or `false` |

How the settings work together:

- **Thresholds include everything more severe.** `high` fails the build on any High or Critical finding.
- **Thresholds apply only when `onIssuesFound` is `FAIL`.** With `CONTINUE`, a met threshold is reported in the log and the build result does not change.
- **`failBuildOnErrors`** covers a scan that can't finish: Moole is unreachable, the token is rejected, the upload is too large, or the scan times out. When it is `false`, the error is logged and the build continues without checking thresholds.
- **`colorOutput`** needs a plugin that renders ANSI colors in the console, such as [AnsiColor](https://plugins.jenkins.io/ansicolor/).

## Development

You need Java 21 or newer, and Maven.

```bash
mvn clean verify     # build, run the tests and SpotBugs
mvn hpi:run          # start a local Jenkins with the plugin at http://localhost:8080/jenkins
```

#### Contributors

moole-plugins

## Reporting issues

Report bugs and feature requests in this repository's GitHub issues. Report security vulnerabilities privately through the [Jenkins security process](https://www.jenkins.io/security/reporting/).

## License

[MIT](LICENSE.md)
