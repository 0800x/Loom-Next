# Candidate real group roster/removal instrumentation, based on exact 0ffe70e1
Copy three files: GroupPeerFixture.java, LoomTelegramGroupEndToEndTest.java,
scripts/verify-group-ui-instrumentation.py. Preserve current candidate source set,
workflow and egress stage. This extends the existing exact test method and requires
the already delivered original MLS membership backend, real group ProfileActivity,
localized owner/member role resources and current actual group header/host glue.
 
After current bidirectional/recreate test, the disposable actual peer obtains its
authenticated native roster: owner is native app, member is peer, self and device
key fingerprints independently known. Test enters exact original ChatAvatarContainer
group header and original ProfileActivity; actual UserCells show owner/self and
member/device rows. Inspect real owner device public fingerprints, verify there is
no Remove action for owner, close. Inspect actual member details, verify exact
root/device/MLS signing fingerprints against peer's actual native roster. Click
custom tagged Remove positive, then exact second confirmation Cancel; require
unchanged epoch/revision and both real roster rows. Repeat both actual positive
actions and require remote original MLS local state now inactive, role NONE,
one remaining owner, and rejected actual coordinator SEND before staging any
operation. Require original ProfileActivity roster has exactly one fewer row and
the real owner cell, no removed peer cell. No screenshots, real user accounts,
credentials, native secret logs or public APK. Four new explicit E2E markers must
all be present in exact successful test. No membership add UI claim (backend add
is separately verified, optional future third disposable device test).
