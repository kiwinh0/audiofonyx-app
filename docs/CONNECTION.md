# Connect to Audiofonyx Server

AudioFonyx uses a revocable access token to connect to your server. The native API contract, account connection and playback have been verified in an isolated Android emulator.

1. Open your Audiofonyx Server in a browser and sign in with the account you want to use on the phone.
2. Open the account menu and select **Access tokens**. Choose **Create token** and give it a recognizable label, such as `AudioFonyx phone`. The server displays the token only once.
3. In the app, enter your server's address and paste the token into the separate token field. Do not put a token in the URL or share it in screenshots or logs. HTTPS with a valid certificate is preferred for remote access (including a reverse proxy or private tunnel). For LAN or VPN connections, HTTP is supported for a numeric private IP address, including RFC 1918, the 100.64.0.0/10 Tailscale range, and IPv6 unique-local addresses. Confirm that you trust the private network before connecting; HTTP does not encrypt the token or audio by itself. Public addresses and hostnames must use HTTPS. For HTTP on a VPN, use the numeric private VPN address.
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
