# Router-free Guardian delivery

The Blind profile saves an SOS or confirmed voice message in its outbox and prepares an encrypted packet for each linked Guardian. A nearby V-Sense phone can receive it using Wi-Fi Direct. A previously paired Bluetooth phone can be saved as a fallback relay. A relay can carry the packet to another participating phone or upload it when Android has a validated internet connection. The relay can use its own mobile data. The sender and relay do not need a shared access point or a connection to the laptop Hub.

```mermaid
flowchart LR
    A[Blind profile] -->|Wi-Fi Direct or paired Bluetooth| B[Nearby opt-in relay]
    B -->|Encrypted handoff if needed| C[Another opt-in relay]
    B -->|HTTPS when internet returns| D[Hosted Guardian mailbox]
    C -->|HTTPS when internet returns| D
    D --> E[Linked Guardian inbox]
```

## Set up once

1. Deploy the [Guardian mailbox](../backend/README.md#hosted-service) to a public HTTPS hostname. For a rollout where all phones use the same service, build Android with `-PvsenseGuardianMailboxUrl=https://your-mailbox-hostname` so the address is prefilled. The laptop Wi-Fi fixture remains available for legacy mailbox tests.
2. Open **Online guardians** on the sender, sign in while online, link the intended Guardian, and refresh the mailbox. This saves the Guardian list and a send-only radio grant for offline use. Allow **Nearby devices** in **Radio files**. On older Android versions, Wi-Fi Direct discovery may also require Location to be on. [Android Wi-Fi Direct](https://developer.android.com/develop/connectivity/wifi/wifi-direct)
3. On a carrier phone with either a Blind or Guardian profile, open **Radio files** or **Radio relay** and enable **Carry Guardian alerts for nearby people**. The mailbox address comes from the build or that phone’s mailbox setup. If needed, enter the same hosted address once. The carrier does not need the sender’s credentials or contact list.
4. For Bluetooth fallback, pair the two phones in Android settings once and save the carrier in **Set up Bluetooth fallback** on the sending phone. Wi-Fi Direct can find an opted-in phone without saving it first. Android can ask the users to approve a new connection. [Android Bluetooth connection behavior](https://developer.android.com/develop/connectivity/bluetooth/connect-bluetooth-devices)

On the main screen, say **“Hey Rubix,”** then **“Send a message to my guardian.”** Dictate the message and say **“Yes.”** Say **“Emergency”** or **“I fell”** to start the cancellable five-second SOS countdown. The SOS button uses the same queue. The spoken response distinguishes a saved alert from confirmed delivery.

Offline voice commands use the phone’s installed on-device speech recognizer and language pack. Check speech with mobile data off before the relay test. The SOS button can queue an alert when speech recognition is unavailable. When the mailbox session expires, sign in again while online to renew the radio grant.

## What happens in the background

- The sender creates one packet per linked Guardian. Each packet encrypts the message and eligible SOS location to the mailbox public key. The nearby phone receives ciphertext and routing metadata. SOS packets go first. Camera snapshots are excluded from this radio path.
- The relay saves the packet before reporting that it is stored. Its background upload uses the configured hosted mailbox address. A packet cannot supply a server URL. The cloud checks the ciphertext, the sender’s send-only grant, session expiry, and current Guardian consent. Copies of the same alert produce one inbox item per Guardian.
- **Queued for radio delivery** means the sender has no cloud receipt yet. **Accepted by server**, **Received on Guardian device**, and **Acknowledged by Guardian** are separate states. The sender can refresh these receipts once it has internet. The Guardian inbox polls while open or while the Guardian’s background sync is enabled. Android can delay background work or require the user to reopen V-Sense after force-stop. [Android foreground-service restrictions](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start)
- Packets can make up to six handoffs. SOS expires after 24 hours and ordinary messages after seven days. If no relay passes nearby, or every carrier remains offline until expiry, the alert cannot reach the Guardian.
- Scene requests use a separate packet to the chosen AI Hub. The laptop stays in the scene-processing path. Guardian alerts use the hosted mailbox and do not require a laptop.

## Physical acceptance tests

| Test | Setup | Expected result |
| --- | --- | --- |
| Wi-Fi Direct without a router | Disconnect both phones from saved Wi-Fi networks, disable mobile data, keep Wi-Fi enabled, and enable carrying on one phone. | The sender can issue a synthetic SOS from the main screen. The carrier stores it while offline. The hosted inbox is still empty. |
| Delayed upload | Move the sender away or turn it off. Enable mobile data only on the carrier. | The existing packet reaches the Guardian inbox once, without the sender reconnecting. |
| Bluetooth fallback | Pair the phones, save the carrier as fallback, turn Wi-Fi off, and leave Bluetooth on. | A confirmed test message is stored on the carrier and uploads once that phone has internet. |
| Two radio hops | A hands to B while all phones are offline. B later meets C. Only C gets internet. | C uploads the same packet and the Guardian inbox shows one alert. |
| Cancellation and privacy | Cancel the countdown, then send a separate SOS with location sharing disabled. | The cancelled SOS leaves no outbox item. The second SOS reaches only the linked Guardian and contains no location or snapshot. |
| Radio unavailable | Keep all opted-in relays out of range. | The sender reports that the alert is queued and delivery has no confirmation. |

## Fall sensing and LoRa

Automatic fall detection needs a sensor source and validation with real wear conditions, a cancellation window and a false-alarm test set. The spoken **“I fell”** trigger works today. A future sensor should feed the same cancellable SOS entry point.

The packet format is independent of Wi-Fi Direct and Bluetooth. Once the LoRa hardware is selected, add an adapter for its phone connection and test fragmentation, acknowledgments, retries, regional radio constraints, and hop limits on that hardware. Carry emergency text and permitted location first. Keep camera data on higher-bandwidth links.
