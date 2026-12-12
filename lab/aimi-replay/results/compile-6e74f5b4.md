# Compile check for `6e74f5b4`

- Link: https://github.com/Eretikstas/Apex/actions/runs/48979864721
- Full commit: `6e74f5b481e35d1f5004dd4d13dc7167e2a49f4e`
- Conclusion: **failure (compile)**

- Set up job: success
- Checkout: success
- Set up JDK 21: success
- Set up Gradle: success
- Compile replay test sources only: success
- Test AutoISF weight boundaries: success
- Run replay audit helper tests without replay inputs: success
- Test adaptation status builder and dashboard presenter: failure
- Test in-memory AIMI status through APSResult wrapper: skipped
- Assemble laboratory FullDebug APK: skipped
- Upload laboratory APK: skipped
- Post Set up Gradle: success
- Post Set up JDK 21: success
- Post Checkout: success
- Complete job: success

Errors (first 40 lines):
```text
> Task :ui:dataBindingMergeDependencyArtifactsFullDebug FAILED
> Task :plugins:main:dataBindingMergeDependencyArtifactsFullDebug FAILED
* What went wrong:
* What went wrong:
BUILD FAILED in 9s
```
