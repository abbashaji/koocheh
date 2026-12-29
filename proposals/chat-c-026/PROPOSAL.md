# Make Koocheh build and work between two phones, v2 (adds second-audit fixes)

Final: yes

| id | title | depends on | outputs |
|---|---|---|---|
| C-026 | Make the Gradle build configure and add a pinned Gradle runner | C-001, C-002, C-003, C-004, C-005, C-006, C-007, C-008, C-009, C-010, C-011, C-012, C-013, C-014, C-015, C-016, C-017, C-018, C-019, C-020, C-021, C-022, C-023, C-024, C-025 | scripts/gradle.sh |
| C-027 | Compile and test all modules and the app, produce a debug APK |  | modules/storage/build.gradle.kts |
| C-029 | Launch into real screens with PIN setup, unlock and saved profiles |  | app/src/main/kotlin/org/koocheh/AppRoot.kt, app/src/main/kotlin/org/koocheh/data/ProfileRepository.kt, app/src/test/kotlin/org/koocheh/ProfileRepositoryTest.kt |
| C-030 | Two-way GATT channel so a phone can also answer a peer |  | modules/transport-ble/src/test/kotlin/org/koocheh/transport/FramingTest.kt |
| C-031 | Encrypt the peer channel before any disclosure data is sent |  | app/src/main/kotlin/org/koocheh/net/SecureChannel.kt, app/src/test/kotlin/org/koocheh/net/SecureChannelTest.kt |
| C-032 | Ask for permissions and run discovery in the foreground service |  | app/src/main/kotlin/org/koocheh/BluetoothPermissions.kt |
| C-033 | Connect sightings to signals and the hello tiers on both phones |  | app/src/main/kotlin/org/koocheh/net/SessionOrchestrator.kt, app/src/test/kotlin/org/koocheh/net/SessionOrchestratorTest.kt |
| C-034 | Deliver chat messages between matched phones and expire them |  | app/src/main/kotlin/org/koocheh/net/ChatExchange.kt, app/src/test/kotlin/org/koocheh/net/ChatExchangeTest.kt |
| C-035 | Invite activation with a trusted issuer chain and QR | C-034 | app/src/main/kotlin/org/koocheh/ui/invite/InviteScreens.kt, app/src/test/kotlin/org/koocheh/InviteFlowTest.kt |
| C-036 | Wire decoy view, panic wipe, PIN limit, launcher disguise and block | C-035 | app/src/main/kotlin/org/koocheh/ui/decoy/DecoyScreen.kt, app/src/main/kotlin/org/koocheh/data/BlockList.kt, app/src/test/kotlin/org/koocheh/SafetyWiringTest.kt |
| C-037 | Add tiered photo reveal, pilot consent and export, and APK sharing |  | app/src/main/kotlin/org/koocheh/data/PhotoStore.kt, app/src/main/kotlin/org/koocheh/ui/settings/PilotScreen.kt, app/src/test/kotlin/org/koocheh/PhotoStoreTest.kt, app/src/test/kotlin/org/koocheh/Pilot |
| C-039 | End-to-end two-phone test and manual phone checklist |  | app/src/test/kotlin/org/koocheh/integration/EndToEndTest.kt, docs/testing/two-phone-checklist.md |
