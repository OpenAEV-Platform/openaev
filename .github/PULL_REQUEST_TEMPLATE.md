<!--
Thank you very much for your pull request to the OpenAEV project! We as a community
driven project depend on support and contributions like this!

Thus already a BIG THANK YOU upfront to you for choosing to help with your PR.
-->

### Proposed changes

*
*

### Testing Instructions

1. Step-by-step how to test
2. Environment or config notes

### Related issues

<!--
Keep one line per issue:
"Closes #n" when this PR finishes the issue: it is closed at merge.
"Related #n" when this PR is only one step of it (sub-task, epic, feature-flag issue before the flag is removed): it stays open.
-->
* Closes #ISSUE-NUMBER
* Related #ISSUE-NUMBER

<!-- If the related issue is in a private repository, do not link or reference it here. Use "* N/A" and link this public PR from the private issue instead. Agents use "* N/A" only when the author explicitly says the issue is private. If there is no issue, leave this section empty: the title check fails on purpose, do not add "* N/A" or an invented issue to turn it green. -->

### Checklist

<!--
Please submit the source code in a way, where you could honestly say `This code is finished`.
If you feel that there are possibilities for improving the code quality, please do so.
By doing this, you are actively helping us to improve the quality of the entire OpenAEV project.
-->

- [ ] I consider the submitted work as finished
- [ ] I tested the code for its functionality
- [ ] I wrote test cases for the relevant uses case
- [ ] I added/update the relevant documentation (either on github or on notion)
- [ ] Where necessary I refactored code to improve the overall quality
- [ ] For bug fix -> I implemented a test that covers the bug

<!-- _NOTE: these things are not required to open a PR and can be done afterwards / while the PR draft is open._ -->
<!-- For completed items, change [ ] to [x]. -->

### Deployment

<!--
Tick the box to build this branch and deploy it to a staging environment; the
link appears under the box once the first deploy succeeds. While ticked, every
new commit is redeployed; untick it to stop. The deployment panel shows the
state of the latest commit: while it is being deployed, the previous one stays
live. Only users with write access can deploy: a box
ticked by anyone else, or a commit pushed by anyone else, unticks it again.
Fork PRs cannot be deployed, and the box does nothing on them: a maintainer
pushes the branch to this repository and deploys from a PR on it. While a PR
has a merge conflict, the box does nothing either: solve the conflict, or
comment `/deploy`. Keep the trailing marker comment on the checkbox line.

The env block below is the exact environment of the deployment: add, change or
remove variables there. This PR is public: never put a secret in it. Allowed:
SPRING_PROFILES_ACTIVE (comma-separated profile names) and OPENAEV_* keys,
except those the staging platform sets (license, base URL, admin, RabbitMQ, S3,
healthcheck and metrics keys, instance id, OpenCTI, IMAP) and keys containing
TOKEN, PASSWORD or SECRET: secrets cannot be passed to a feature branch yet
(#10486). Values: letters, digits and _ . , : / @ * + = - only (no spaces),
256 characters at most; 20 variables at most.
Changing the block while the box is ticked redeploys. The line written under
the block says whether these variables are the ones live. Keep the marker
comment above the block.
-->

- [ ] 🚀 Deploy this branch to a staging environment <!-- feature-deploy -->

Environment variables of the deployment (public, no secrets): <!-- feature-deploy-env -->

```env
SPRING_PROFILES_ACTIVE=ci,test-feature-branch
OPENAEV_ENABLED-DEV-FEATURES=*
```

### Slack handle (optional)
<!--
If you are on the Filigran Community Slack (https://community.filigran.io), you can add your handle
so reviewers can reach you if they have questions about this PR. Note that this PR is public.
-->
*

### Further comments

If this is a relatively large or complex change, kick off the discussion by explaining why you chose the solution you did and what alternatives you considered, etc...
