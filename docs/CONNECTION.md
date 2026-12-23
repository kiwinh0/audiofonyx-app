# Connect to Audiofonyx Server

AudioFonyx uses a revocable access token to connect to your server. There are two ways to give it one.

## With your username and password

Enter your server's address, keep **User** selected and type your account's details. If the account has two-step verification, the app then asks for the code. The password is sent once to have the server issue a one-year media token labelled with the phone's model, and it is not stored. The token appears among your account's tokens on the server, where you can revoke it; after a year, sign in again. The address rules below apply here too, and HTTP does not encrypt the password.

## With an access token

The app keeps only that token. The native API contract, account connection and playback have been verified in an isolated Android emulator.

1. Open your Audiofonyx Server in a browser and sign in with the account you want to use on the phone.
2. Open the account menu and select **Access tokens**. Choose **Create token** and give it a recognizable label, such as `AudioFonyx phone`. The server displays the token only once.
3. In the app, enter your server's address and select **Token** and paste it. Do not put a token in the URL or share it in screenshots or logs. HTTPS with a valid certificate is preferred for remote access (including a reverse proxy or private tunnel). For LAN or VPN connections, HTTP is supported for a numeric private IP address, including RFC 1918, the 100.64.0.0/10 Tailscale range, and IPv6 unique-local addresses. Confirm that you trust the private network before connecting; HTTP does not encrypt the token or audio by itself. Public addresses and hostnames must use HTTPS. For HTTP on a VPN, use the numeric private VPN address.
4. To disable the device's access, return to **Access tokens**, select the token's revoke action, and confirm. Use separate tokens for devices you may want to revoke independently.

The Android client uses Android-backed credential storage and keeps accounts separate. Legacy provider profiles are not used in the new connection flow. Existing profiles, downloads, and caches must not be deleted or reassigned automatically. Complete any sign-in on the phone rather than in Android Auto.

## Change a saved server address

Reconnect to the existing address on a server that supplies an authenticated
installation ID. Then open the saved account menu and choose **Change address**.
Enter the new address and a token for the same account. Review and explicitly
confirm the old and new addresses. The app requires the same installation ID and
user before saving the change; the local account and its downloads remain
scoped to the original profile. It does not merge a second saved profile at
the destination. If the old address no longer works and the app had not already
recorded its installation ID, add the new address as a separate account.

An installation ID is not a proof of separate hardware: a restored server
copy may share it. Confirm the new URL only when you trust that it represents
the same installation and library. HTTPS is preferred; moving to a private HTTP
address still requires explicit network consent.
