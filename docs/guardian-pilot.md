# Online Guardian pilot

Use the updated **V-Sense Pilot** on both phones with the laptop running the [Guardian mailbox](../backend/README.md) and both phones on the same Wi-Fi. The mailbox is separate from the laptop AI Hub and works with the Hub switched off.

1. On the Guardian phone, sign in to a local Guardian app profile and open **Online inbox**. Choose **Register an online account**, enter the mailbox address, certificate SHA-256 pin, and enrollment code from the laptop's `backend/state` folder. Pick a unique online username and a password of at least 12 characters.
2. On the sending phone, sign in to a Blind person profile. From camera settings, scroll the tabs to **Online guardians**. Register a separate online account using the same address, pin and enrollment code.
3. On the sender, enter the Guardian's exact online username and create an invitation. Enable SOS location or snapshot sharing only if you want that Guardian to receive it. Copy the one-use code and give it privately to the intended Guardian, who enters it in **Online inbox → Accept guardian invitation**.
4. On the sender, choose **Message** for that Guardian, enter synthetic text, and send it. On the Guardian, open **Online inbox** and tap **Refresh mailbox** if needed. Tap **Acknowledge alert**, then refresh the sender's mailbox and check the delivery status.
5. To test SOS, tell your paired Guardian first that it is a test. Use the five-second SOS countdown, verify Cancel once, then test sending. Check each linked Guardian's receipt independently. A Guardian can enable notification permission for generic notifications without message text or shared location on the lock screen.

The pilot uses the Android foreground inbox service while the Guardian app session is active and WorkManager for deferred sync and outbox retries. Foreground polling is an application notification path. Firebase push, force-stop behavior, cross-network delivery, release signing and distribution require their own verification. Use synthetic content for testing. Retain manual phone contact options for real emergencies.

## Two-phone verification

Install the app and instrumentation APKs on both designated test devices. The following tool uses a separate HTTPS fixture and fresh synthetic accounts. It tests delivery to the recipient phone after restarting the service, follows the received and acknowledged states back to the sender, and outputs timing events without message content.

```powershell
.\.venv\Scripts\python.exe backend/tests/check_pilot_phones.py --host <laptop-wifi-ip> --adb D:\AndroidStudio\Sdk\platform-tools\adb.exe --sender <sender-serial> --guardian <guardian-serial>
```

Add `--postgres-config backend/state/postgres-url.txt` when testing PostgreSQL. The script creates a temporary schema for its fixtures. It uses temporary SQLite storage by default. The fixture service is separate from the live pilot on port 8767.

For a healthy-network timing check, add `--healthy-samples 12` with both handsets connected. This run cancels a five-second SOS countdown, checks that cancellation queues nothing, and measures server acceptance to device receipt for the subsequent synthetic samples.
