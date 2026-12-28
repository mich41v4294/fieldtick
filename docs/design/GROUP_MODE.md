# Group mode: design

Status: design for implementation, revised after independent review (Room v13 — v9 `voice_notes`, v10 pressure, v11 check sources and v12 coverage/sweep were taken first, new modules `:core:group`, `:core:group-transport-nearby`, `:core:group-transport-lan`, `:feature:group`).
Audience: the agents implementing group-core, group-transport and group-ui in parallel, and their reviewers.
Everything here is binding; the owner's decisions are in section 12. "Revised after review:" marks text changed by the independent design review (`reports/group-design-review.md`).

## 0. Goal and non-goals

Friends who prospect together see each other on the map, see each other's new finds, and end up with one shared record of the outing, with no server, no accounts, no mobile signal needed.

| Goal | Consequence for the design |
|---|---|
| No server, works offline | Peer-to-peer transports only (Nearby Connections, LAN). No relay, no rendezvous service. |
| Survives disconnections | Replicated append-only logs + anti-entropy on every (re)connect + store-and-forward relay through third members. |
| Privacy: "no data collected" stays true | Everything sent to friends is end-to-end encrypted with keys the developer never sees. Nothing is sent unless the user created or joined a group and an outing is running. |
| Fits the app | A group outing is a normal local Session plus a group overlay. Map, Records, export, coverage and sweep all read it. |

Non-goals (v1): chat (no free-text messaging; finds carry notes), voice, internet relay, cross-group identity, long-range radio (this is phone radio range, section 3.5), editing someone else's finds, a group admin console.

Terminology: **member** (one install = one identity), **group** (long-lived circle of friends: name, roster, keys), **outing** (one shared walk inside a group, has start/end, its own key), **stream** (one member's append-only log within one scope), **scope** (the control scope of a group, or one outing), **link** (a live connection to a direct neighbour), **presence** (ephemeral live position, not logged).

## 1. Concepts

### 1.1 Identity (per install)
Created lazily on first create/join. Never backed up, never exported (a restored phone is a new member, which also removes any risk of reusing a sequence number).

| Field | Type | Notes |
|---|---|---|
| signKey | ECDSA P-256 key pair | Android Keystore, hardware-backed where available (TEE; no StrongBox, too slow), software fallback. Signs envelopes. |
| agreeKey | ECDH P-256 key pair | Keystore, purpose AGREE_KEY (minSdk 31 supports it). Receives key wraps. |
| memberId | 16 bytes | `SHA-256(signPub65 || agreePub65)[0..16)`, hex (32 chars) in text form. Self-certifying: nobody can claim another member's id. |
| displayName | text, 1..24 chars | Chosen by the user (default: empty, must be set before first create/join). Per group overridable. No device name, no account. |
| colour | ARGB from a 12-colour palette (colour-blind safe, each also has an initial + pattern) | Chosen by the user; the organizer's roster resolves duplicates by suggesting the nearest free colour. |

### 1.2 Roles
Two roles, deliberately minimal.

| Role | Count | Can |
|---|---|---|
| organizer | at least 1 (the creator first; any organizer promotes others, group-orgs section 16) | everything a member can, plus remove (revoke) a member, rekey, dissolve the group, promote, demote, hand over |
| member | any | invite others (endorse, sharing outings from the admission on only, 16.5), start/end an outing, share, leave |

Rationale: friends' groups are small and trusting. Any-member invite matches how groups form in the field. Co-organizers (section 16) keep removal and key rotation available when the first organizer is not at the outing; concurrent organizer actions follow the deterministic rules of 16.3. Decision D2: organizers only remove; no majority revoke.

### 1.3 Group, outing, session
```
Group (long-lived, local to each member)
 ├─ control scope  (scopeId = groupId): profiles, endorsements, revocations, key wraps, outing announcements
 └─ Outing 0..n    (scopeId = outingId): fixes, finds, alarms, coverage, sweep plans, outing end
       └─ each member's LOCAL Session (existing `sessions` row) is linked to the outing by `sessions.groupOutingId`
```
- Starting an outing = writing `OutingStart` + fresh outing key wrapped to every active member. Any member can start. Others get a notification "Alex started an outing: Hřebeny" with Join / Not now. Joining links the member's running session, or starts one (user confirmation, once per outing).
- Ending: each member writes `OutingLeave` when they stop sharing; the outing is `ENDED` locally when every active member left, or after 12 h with no event (auto-close, setting-free constant).
- Outside an outing nothing is advertised or transferred (except user-opened "Group" screen doing a light control-scope sync, section 3.6).

### 1.4 Key hierarchy and who may read what
| Key | Scope | Created by | Distributed | Rotated when |
|---|---|---|---|---|
| Control key CK(gen) | group control scope | organizer at create | wrapped per member (ECDH-wrap) | a member is revoked/leaves (organizer issues `KeyUpdate`), or the organizer wishes |
| Outing key OK(outingId, gen) | one outing | member who starts it | wrapped per active member inside `OutingStart` (and re-wrapped by anyone's `Welcome` for mid-outing joiners) | a member is revoked/leaves mid-outing (organizer issues `OutingRekey`) |

Consequences (stated to the user in the join screen): a new member receives the keys of earlier outings only within the history window the approver chose (section 16.5, default "from now on"; only an organizer may choose an earlier start), so it cannot read the rest of the group's history unless a member explicitly re-shares (a normal trip-share file). Outing names and start times are sealed under each outing's own key (envelope v5, 4.3), so the control key alone does not read them. A removed member keeps what they already received but gets nothing new.

## 2. Joining and security

### 2.1 Threat model
| Threat | Handled by | Residual |
|---|---|---|
| Passive eavesdropper on Bluetooth/Wi-Fi/LAN | AES-GCM on every envelope and every link frame; Nearby adds its own UKEY2 | Radio metadata (someone is advertising) |
| Active MITM on the transport | Mutual authentication with ECDSA signatures over a transcript that includes the join secret / roster keys | none for QR join; typed-code join uses SPAKE2 (2.3), 3 tries, plus the approval confirmation code |
| Stranger nearby tries to join | Needs the invite secret (QR) and the inviter's explicit approval tap | Shoulder-surfing the QR while it is shown (QR expires in 10 min, single use) |
| Malicious/compromised member forges another member's data | Per-event ECDSA signature by the writer; relays cannot forge | A member can lie about their own data |
| Member equivocation (two different events with the same (stream, seq)) | Detected on apply: marked `suspicious`, both kept as evidence, UI warns | No automatic ban |
| Lost/stolen phone | Organizer revokes; keys rotate; phone's old keys cannot read new data | Data already on the phone; screen lock is the user's defence. Remote wipe is impossible without a server and is not promised |
| Replay | (stream, seq) idempotency; handshake nonces | none |
| Developer or Google reading data | No server; Nearby sees only ciphertext | Play services telemetry about Nearby use is Google's, disclosed in PRIVACY |

Backward secrecy (group-orgs, 16.5; group-decisions): a new member reads only the outings inside the history window its approver chose (only an organizer may reach back before the admission; every phone checks it, 16.5): each outing has its own key, and the joiner receives the keys (every generation) of the outings in the window and of those running when it joins, nothing else; sync never sends it the other outings' data. From envelope v5 an outing's name and start time are sealed under that outing's own generation-0 key, so the control key the joiner receives does not read them either.

**What a new member can still see of outings outside its window** (accepted, owner decision): it holds the control log, every generation included (it needs every control envelope to complete authority events' pasts, 16.2, even those it cannot open). From the signed envelope headers, which are in the clear on every envelope: that an `OutingStart` exists, who wrote it (the starter) and its writer's hybrid time (within minutes of the start), its size. From the control-key-readable payload (only for generations it holds): the outing id, the key check, and whom its first key was wrapped to (the members at the start). From key grants and outing key updates (signed, not encrypted): that an outing got further key generations and to whom. So it learns that an outing happened, roughly when, who started it and who was there, and how much was written, never its name, exact start, tracks, finds, alarms or coverage. Anyone who already holds old data can re-share it.

**Membership and role events are signed but not encrypted** (owner decision 5). `Role`, `Revoke`, leaves, dissolves and `SeqSkip` (from v4), `Endorse` (from v5: a member admitted after a rotation must read a re-admission written under an older key, 2.7) and key material are kind 1: every member reads them under any key generation, so no phone ever waits for a key to judge who may act. Rationale: they hold only roster facts (who joined, left, was removed, who is organizer, cutoffs) that every member sees on the member list anyway, and a removed member already knew the roster up to its removal; what it can still learn from a stale peer is the roster after it, never data. Encrypting them would let a member without some old key generation never complete an authority event's past (the sims found exactly that with encrypted `SeqSkip`s).

There is **no per-message forward secrecy**; there is per-outing key isolation, rekey on removal, and ephemeral ECDH for join and key wraps (so a later compromise of an identity key does not reveal past join/wrap traffic). Re-keying every message would break random-access anti-entropy. Documented in PRIVACY as "encrypted in transit and at rest on friends' phones is not promised; each friend keeps the data you share with them".

### 2.2 Primitives (no new dependency)
Revised after review: minSdk is 31, where Android's JCA lacks Ed25519/X25519 (API 33+). Keystore `PURPOSE_AGREE_KEY` (ECDH P-256) is API 31+, so it is available. Tink (Apache-2.0) was considered: the licensee allowlist is extensible, so licensing is not the reason to skip it; the reason is that Tink Android cannot hold asymmetric signing/agreement keys in the Keystore (only AES master keys), so it would not remove any of the construction we still write (nonce management, wraps, join) and would add ~1 MB. Decision: JCA only, one small construction, test vectors. Encoding note: `ECPublicKey.getEncoded()` is X.509 SubjectPublicKeyInfo; the wire form is the 65-byte uncompressed point, converted both ways in `GroupCrypto` (with an on-curve check on parse). Use only what Android and the JDK both provide, so `:core:group` stays pure JVM and unit-testable:

| Need | Primitive | JCA name |
|---|---|---|
| Signatures | ECDSA P-256, SHA-256, raw r||s (64 B) | `SHA256withECDSA` (convert DER<->raw) |
| Key agreement | ECDH P-256 | `ECDH` |
| KDF | HKDF-SHA256 (RFC 5869, ~20 lines on `HmacSHA256`) | `HmacSHA256` |
| AEAD | AES-256-GCM, 128-bit tag | `AES/GCM/NoPadding` |
| Hash | SHA-256 | |
| Randomness | `SecureRandom` | |

GCM nonce = `u32 0 || u64 seq` big-endian (12 B) under a **per-writer subkey** `HKDF(key, info="ft.grp.ev.v1"||memberId)`; (subkey, seq) is unique only if a member **never reuses a seq even after a crash, power loss or restore** (revised after review, see 4.1: seq blocks are reserved ahead, the group DB uses `synchronous=FULL`, and a gap is closed by `SeqSkip`, never by a new event at an old seq). Presence uses a random 96-bit nonce under its own subkey (`info="ft.grp.pres.v1"||memberId`); blobs use `info="ft.grp.blob.v1"` (separate subkeys, so the three nonce spaces can never collide). Link frames use random 96-bit nonces under per-link keys (fresh key per link, far below the 2^32 bound). The `GroupCrypto` interface (section 6) is the only place primitives appear; tests use a JDK implementation, production uses Keystore for the two private keys and JCA for the rest. Licences: all JDK/Android, nothing to add to NOTICE.

### 2.3 Invite and join (QR)
The QR feature (qr-labels) provides generate/scan; group-ui only supplies the payload and consumes the scanned string. Payload (CBOR-free, `ft-grp1:` + base64url of the byte layout):

```
InvitePayload v1 (bytes)
  u8   version = 1
  16B  groupId
  16B  inviterMemberId
  65B  inviterAgreePub          (pins the inviter: stops a MITM from substituting its own key)
  16B  inviteSecret             (CSPRNG, single use)
  u64  expiresAtMs              (now + 10 min)
  u8   transportHints           (bit0 nearby, bit1 lan)
  str  groupName (utf8, <=24)
  u32  lanPort                  (0 if none; the inviter listens only while the invite screen is open)
  total ~ 150 bytes -> QR version ~9, error correction M
```

Handshake (all messages are Nearby bytes payloads / LAN frames, each AES-GCM under the derived key where noted):

```
Joiner                                                        Inviter (screen showing QR)
 scan QR; start discovery (service hint from groupId+inviteSecret)    advertising while QR visible
 generate ephemeral ECDH Ej
 JoinHello { Ej.pub, nonceJ(16), mac = HMAC(inviteSecret, "hello"||Ej.pub||nonceJ) } ----->
                                                         verify mac; reject if expired/used
                                                         generate Ei; Z = ECDH(Ei, Ej)
                                                         Kj = HKDF(Z, salt=inviteSecret, info="ft.grp.join.v1"||nonceJ||nonceI)
        <----- JoinChallenge { Ei.pub, nonceI(16), AEAD_Kj(inviterSignPub, Sig_inviter(transcriptHash)) }
 derive Kj; verify inviter signature and that inviterAgreePub/memberId match the QR (pin)
 JoinRequest { AEAD_Kj(signPub, agreePub, displayName, colour, Sig_joiner(transcriptHash)) } ----->
                                       inviter UI: "Add <displayName> to <group>?" [Add] [Decline]
                                       (shows Nearby authenticationDigits too as a second check)
        <----- JoinWelcome { AEAD_Kj( Endorse(joiner) signed by inviter, CK(gen) + gen,
                              roster [(memberId, signPub, agreePub, name, colour, role)],
                              active outing: outingId, OK(gen), name, startMs, my cursor hint,
                              organizerId ) }
 store keys + roster; write own MemberProfile (control stream seq 1); connect to others
```
transcriptHash = SHA-256 of all handshake bytes in order. The invite is consumed after one successful join (or 10 min). A failed attempt (bad MAC) does not consume it but is rate-limited to 5 tries then the invite is void. The inviteSecret has 128 bits, so an offline attacker who records the handshake learns nothing.

Revised after review: (a) a bad-MAC `JoinHello` is **ignored and does not count** toward the limit (it costs one HMAC; counting it would let any stranger in radio range void every invite with five junk packets); only one handshake runs at a time, and a declined or timed-out handshake does not consume the invite. (b) A stranger who photographed the QR is a rogue joiner, not a MITM, and the approval tap is the only control. So the approval screen shows the name the joiner typed plus a **confirmation code** (4 digits derived from `Kj`, `HKDF(Kj, "ft.grp.confirm")`) that the joiner's phone shows as well; the inviter must read it against the phone of the person standing in front of them ("Does their phone show 4271?"). A racing stranger's phone shows a different code. The Nearby authentication digits are not used for this (our handshake is already end-to-end authenticated).

**Typed join code (decision D1, phase 1, revised after review).** For phones that cannot scan (no camera access, remote-ish setups), the invite screen also shows an 8-character code (Crockford base32, 40 bits) with the same 10-minute expiry. A short code is brute-forceable offline from a recorded handshake, so it is only ever used as the password of a **PAKE**: SPAKE2 from `Spake2.kt` (own pure-Kotlin implementation in `:core:adb`; Ed25519 arithmetic on `BigInteger`, not constant time, acceptable here because the transcript is not attacker-timed over a network of many tries). Work required: extract `Spake2` into a small pure-JVM module `:core:spake2` used by `:core:adb` (sideload only) and `:core:group` (all builds, including Play); the Play build must not pull in the rest of `:core:adb`. Flow: joiner enters the code, discovers the inviter by the rotating join hint `HMAC(code, "join-hint"||bucket)`, runs SPAKE2 over the link; the shared key replaces `inviteSecret` in the handshake above (`Kj` salt = SPAKE2 key), then the same JoinRequest/approval with confirmation code. The typed-code path has no QR pin, so the inviter's identity is authenticated only through the PAKE key (an active attacker gets exactly one online guess per attempt): **3 failed SPAKE2 confirmations void the typed code** (counted here, unlike the QR path). Round-1 fix (R2): voiding ends only the typed path; the invite keeps waiting and its QR still works (`InviteSession.typedCodeVoided` turns true, a typed-code hello is answered "void"), because anyone in radio range can burn the three tries by copying the advertised join hint without knowing anything, while the QR needs the 128-bit secret. The user regenerates only to get a working typed code. The approval screen is mandatory as for QR. A "Nearby 4-digit code only" join stays disabled. QR remains the recommended path.

### 2.4 Endorsement, revocation, leaving
- Roster validity: a member is **valid** iff an `Endorse(subjectMemberId, subjectKeys, name)` event exists written by a valid member, rooted at the organizer's self-endorsement at group creation, and no `Revoke(subject, cutoffSeqPerStream)` by the organizer. Computed by a pure function `RosterState.fold(controlEvents)`, deterministic regardless of arrival order (revocations win over endorsements; an endorsement from a member endorsed later is accepted retroactively once the chain is complete: the fold iterates to fixpoint).
- `Revoke` carries a `cutoff` per stream: the highest seq of the revoked member the organizer had; later events from them are dropped (they hold the old keys and could keep writing). Their already-accepted events stay visible and are marked "former member".
- Leaving = `Leave` event (signed by the leaver), local wipe of keys for the group (data stays until the user deletes the group), and the organizer is asked on next contact to rekey (a "Rekey needed" banner; automatic when the organizer's device sees the Leave).
- **A member's rights end at its leave (round-2 security).** The leaver may keep the old key, so nothing it writes after its own `MemberLeft` (higher seq in its own stream) counts: its endorsements admit nobody (they used to: an accomplice was admitted, granted the rotated key by the organizer and could endorse the leaver back), and an organizer's later `Revoke`, `Dissolve` or `KeyUpdate` is ignored; what it wrote before the leave stays valid, and a re-admitted member's later endorsements count again. The leaver lifts its hybrid clock above every endorsement of itself before writing the leave, so an inviter whose clock runs ahead cannot make that endorsement look like a re-admission. The organizer rotates the control key whenever a member who is no longer active may hold the current generation (any departure at generation 0; otherwise a wrap or grant of that generation, or an event it wrote that opened under it), not only when the departure's hlc is above the last `KeyUpdate` (the hlc is the leaver's own claim).
- **Coming back and removal are different (round-1 fix, e2e #5/#6).** A member who *left* can be invited again by any member: the inviter's new `Endorse` re-admits it when its hlc is above the leaver's latest `MemberLeft` (the leaver's own stream, so "latest" is the highest seq); the inviter lifts its hybrid clock above that leave before endorsing, so every phone folds the same. A self-endorsement never re-admits, nor an endorsement written by a member after its own still-standing leave. A *removed* (revoked) member is out for good with that install identity ("revocations win"): every inviter, organizer or not, refuses its join request before anyone is asked to approve (`JOIN_ERROR` 5, the joiner sees "rejected"), so nobody can hand it the post-removal key; to come back the person needs a new identity (reset of group data on their phone) and a normal invitation.
- **The Welcome lists departed members** (round-1 fix): besides the active roster it carries members who left (state LEFT) and were removed (REVOKED), up to `Limits.MAX_ROSTER` in all, and each running outing's starter. The joiner seeds them with that state: a LEFT seed counts as left unless an endorsement above the joiner's own one re-admits it, a REVOKED seed gets cutoff 0 everywhere (none of its events is accepted) unless the readable `Revoke` says otherwise. Without this a late joiner could never verify events a departed member wrote under the current key (its endorsement is under a key generation the joiner never gets), and a late joiner listed a removed member as active. The joiner now records the real starter of each outing (it recorded the inviter). The Welcome layout changed (pre-release; both sides must run this build).
- Rules added after review: (1) A `KeyUpdate` is valid only if its writer is the current organizer (per `OrganizerTransfer`) and wrote it while a member; a `KeyGrant` only if its writer is the organizer or the member that endorsed the subject, and its key is adopted only when it matches the key check the organizer published (round 2: only the organizer's own grant stops the organizer from granting too, so an endorser's garbage wrap cannot leave the subject on the old key); other writers' key events are dropped. (2) A `Revoke` applied after the revoked member's events were already accepted **purges** every event of theirs with seq > cutoff from `group_events`, projections are rebuilt, and the purged range is recorded as rejected (4.4) so it is not re-requested. Endorsements the revoked member wrote before the cutoff stay valid; the organizer's revoke screen lists them ("Alex also added Jana") so the organizer can revoke those too. (3) **Join/rekey race:** a member endorsed while a `KeyUpdate` was already issued is not in its wraps. Any valid member holding the current key may write `KeyGrant(scope, gen, subject, wrap)` (sealed to the subject's agreePub) for a subject that is valid per the roster fold and has no wrap for that gen; the joiner's inviter does this automatically when it learns a newer gen than it put in `JoinWelcome`, and the organizer does it on seeing an unwrapped `Endorse`. Without this a mid-outing joiner could be stuck on a compromised old key forever.
- Rekey: organizer writes `KeyUpdate(scopeId, gen+1, wraps[memberId] = ECDH-wrap(newKey))` in its control stream. The event is **not** group-key-encrypted (the old key is compromised by definition); its envelope is signed and each wrap is individually sealed. Members adopt the highest gen they have a wrap for; events with an unknown gen are parked and retried when the wrap arrives.
- Link authentication requires the peer to be valid; a mid-outing joiner presents the signed `Endorse` it received in `JoinWelcome` as proof (`LinkAuth.endorsement`), so it can link to members who have not yet gossiped the endorsement.
- Disbanding: the organizer writes `Dissolve`; members keep their local data, drop keys, stop advertising.

### 2.5 Where keys live
- Identity private keys: Android Keystore only.
- Group/outing symmetric keys: encrypted with a Keystore AES key and kept in `noBackupFilesDir/group-keys/` via the existing `SecretCipher` in `:core:data/secret` (same pattern as the MQTT credential store). `allowBackup=false` is already set.
- **Backup/restore/export exclusion (hard requirement; mechanism added after review):** `BackupSource` copies the whole Room file (`snapshotDatabase`), so exclusion needs an explicit step: after the snapshot and before zipping, `DELETE FROM group_*` + `VACUUM` on the copy (and a `group_*`-free `countRows`). On **restore** on the same phone the Keystore identity survives while `group_events`/seq counters are replaced: that would reuse seq numbers and nonces. Therefore restore also deletes the group Keystore aliases, `group-keys/` and `group-blobs/` and wipes the live `group_*` tables (identity regenerated lazily; the user is a new member and must be re-invited). The same wipe runs when the DB is found empty but an identity alias exists (cleared/corrupted DB). Tests: sessions and finds already included are the user's own data. Add a unit test that a backup ZIP contains no `group_*` table and no key file, and that restore yields "no groups", the Keystore aliases are gone and a new identity gets a new memberId (the member's local sessions survive; `sessions.groupOutingId` is cleared on restore).

### 2.6 Data on device and backups (review round 1)
**Where group data lives.** Group tables (`group_*`) and friends' covered cells (`coverage_remote_cells`) are in the Room database; keys, the software-fallback identity, blobs and the declined-proposal details are in `noBackupFilesDir`; the identity key pairs are in the Keystore. App preferences with group ids: `group_find_notified`, `group_outing_offers`, `sweep_proposals`, `group_past`.

**Cloud backup and device transfer.** `allowBackup="false"` stops cloud backup but not an Android 12+ device-to-device transfer, which would copy the database (friends' tracks, finds and names in plain text) to a phone without the keys or the identity. `res/xml/data_extraction_rules.xml` (cloud-backup and device-transfer) and `res/xml/backup_rules.xml` (`fullBackupContent`, older Androids) exclude every domain (`DataExtractionRulesTest`). *Decision:* the database is one file and cannot be split into "mine" and "friends'", photos and voice notes without it are orphans, and preferences refer to database rows and to Keystore-encrypted secrets, so nothing of the app moves phone-to-phone; the user's own data moves with the app's backup (Settings › Backup), which drops group data. Owner to confirm (a later split database could let the user's own data transfer).

**Start-up check** (`GroupDataGuard.checkOnStart`, run by `GroupRuntime.start` before anything loads the identity):
- group data (a group row or friends' cells) but the identity **positively** absent (no Keystore alias, no fallback file; a Keystore that throws counts as "unknown" and nothing is deleted): the database came from another install (device transfer on an OEM that ignores the rules, an old adb backup). Everything of group mode is purged: `GroupStore.wipeAll` (group tables, friends' cells, session links), saved areas' group sweeps, `VACUUM`, the group dirs, the group preferences, and the identity's remains (the key-file cipher). Key files are deliberately not a trigger: a past group the user kept has none.
- an identity but no group data: the database was cleared or replaced; the identity is deleted (as before).
- (round 2) the purge of a database from another install also reduces `outing_archives` to what a backup keeps (friends' finds only as counts) and drops the owner's member id from kept finds' origins (`originTripUuid`), so nothing of friends survives with names, positions or ids.
- Ordering (C5): the check asserts that `IdentityKeyHolder.loaded` is false, and every identity access of the engine goes through `IdentityGate` (`createGroupCrypto(beforeIdentity)`) until the check has looked at the identity, so a Group screen opened during start-up can neither create an identity the check would then mistake for the old one nor keep a cached key the check deleted. The check runs on `Dispatchers.IO` as the first step of group mode's start. The main thread never waits for it: an access there before the check is done fails at once with `GroupNotReadyException` (the group screens show "Try again"; no ANR risk); background threads wait, at most 10 s (`IdentityGateTest`). One `IdentityKeyHolder` serves the engine and the wiper, so a wipe also drops the cache.

**Backups.** The backup copy of the database (`GroupDataGuard.purgeDatabaseFile`) empties every group table and friends' cells, clears session links and group sweeps, pseudonymises kept finds' origins (dropping the owner's member id, below) and rewrites `outing_archives`: friends' finds stay as entries (so "Most finds" still counts them) but lose name, position, dose rate, ratio and uuid, friends' tracks lose their highest dose rate; display names, colours, distances, durations, covered ground and the user's own finds stay. After a restore friends are unranked on "Fair comparison" and "Hottest find" (no reading). Restores purge the restored and the previous database the same way. (Round 2: friends' finds in the backup copy also lose their time and the consent flag, and friends' `allowsPublicSharing` is dropped; `GroupDataGuard.assertPurged` refuses to zip a copy that still holds group data.)

**Leaving, dissolving, removal: Past groups.** A group I left, that was dissolved, or that removed me is no longer a working group; it is listed read-only under *Past groups* on the Group home (opening it shows its leaderboards; my own sessions stay). Before leaving or dissolving, the app asks "Delete friends' data from this group?" (*Keep* / *Delete* pills). A group that ended without my doing shows a banner ("You were removed from …" / "… was dissolved") with the same two answers; a kept group can be deleted later from Past groups. *Delete* runs `GroupEngine.deleteGroupData` (all `group_*` rows, blobs, keys, friends' cells of members in no other group), after first saving the results of every outing of the group (running ones as they are) and then removing friends' find positions from those saved results. After a local leave or dissolve it waits while the engine reports `GroupSummary.leaving` (the event has not reached a peer and the linger time is not over): deleting at once would lose the `MemberLeft` / `Dissolved` before anyone has it. Past groups are the groups that are not working groups: `left`, `leaving`, dissolved, or my roster state is not ACTIVE.

**Invites and rejoining (app side).** Three wrong typed codes void only the typed code (`InviteSession.typedCodeVoided`): the invite screen keeps the QR code and says "The typed code no longer works. Scanning the QR code still does." (`InviteState.Voided` is no longer emitted; an old core that sends it gets the same screen). A removed install that tries to join again gets `JoinFailure.REJECTED`, shown as "This group's organizer removed this phone from the group, so it cannot join again. Ask them if you think it is a mistake." without a "Try again"; the inviter's screen is unchanged. Answers are kept in the `group_past` preferences by the group's archive key; the raw id is dropped once deleted. A remote dissolve or a removal also deletes the declined-proposal details (`onGroupGone`), like a local leave.

**Delete friends' data (round 2, app).** `GroupRuntime.deleteGroupData` (`GroupDataDeletion`) first saves the results of outings without a saved summary and removes friends' exact find positions from every saved summary of the group, and only then deletes the group's data and its entries in `group_find_notified` / `group_outing_offers`; a crash at any step never leaves friends' positions behind. Rejoining a group this phone left: core now treats a group without a control key as left (C1 fixed), so after a restart a new invitation simply works (`GroupFlowsR2Test.aMemberWhoLeftRejoinsAfterARestartByQrAndByTypedCode`). One case remains (core, open): in a group whose keys were renewed earlier, the group loads after a restart with a control key again and my own record unreadable (neither left, leaving nor active); the core refuses the invitation as "already a member" and the join screen says to delete the group's data under *Past groups* first (`JoinFailure.PAST_GROUP`), which works (`aMemberWhoLeftARekeyedGroupCanAlwaysGetBackInAfterARestart`). The same message covers a leave that is still being handed on. **group-final-fix (G-2):** a Welcome whose `seen` (the inviter's causal past) reaches my own `MemberLeft` proves a peer holds my leave, so `acceptWelcome` finishes the leave first and the rejoin goes through. Before this, a leave whose acknowledgement never came back (the link went first) blocked a re-invitation for the 10-minute linger, and the join was refused only after the organizer approved it. An approved join that is never confirmed (`abortWelcome`) is reported on the inviter's screen (`InviteSession.joinNotCompleted`: "Bravo's phone did not finish joining…", invitation still open). **G-7:** with no other active member, a leave or my own dissolve is finished at once: there is nobody to hand it to. **G-11:** once this phone is out of a group (leave handed on, own dissolve, removed), outings still open there are ended locally at about the time last heard of them (nothing written), so Past groups does not show "Running now" for good. **Restore** ends group mode on the phone (new identity, re-invite needed, friends' data removed); the restore confirmation says so.

**Kept finds** record their owner: `originTripUuid = "group:<outingId>:<ownerMemberId>"`. A public share of a kept copy requires the outing's find with that uuid to still belong to that owner (plus the owner's consent and the find's publishable flag); an origin without an owner (kept before this change, or pseudonymised by a backup) is never publishable.

**Notifications.** Friends' alarm and find notifications are limited per member (2 per minute with sound / on their own); more are folded silently into one summary, and only admitted alarms reach the watch.

**Accepted limitations.**
- No phone-to-phone transfer of the user's own data through Android's transfer (see the decision above).
- A purge on start can only see what is on the phone: a database transferred onto a phone that already has a group identity (not a transfer Android offers at setup) is not detected.
- A malicious member can still push up to `Limits.MAX_REJECTED_PER_STREAM` (4 096) payload-free rejected rows per stream; past that, rejections are not remembered and that member's own re-offers are refused again on each sync.
- Friends' data in a past group the user keeps stays until the user deletes it (stated in PRIVACY).

### 2.7 Threat model and accepted limitations (round-1 fix pass, reviewed in round 2)
Decided or found in the round-1 verification (reports `group-r1-*`) and checked again by the round-2 security review (`group-r2-security`); each item says why it is accepted.
- **R1, the joiner trusts the Welcome of its inviter.** `acceptWelcome` seeds the roster and the organizer from the inviter's Welcome, and nothing in it can be checked by the joiner. A malicious member who invites someone controls that joiner's whole view: it can name itself organizer and then revoke or rekey there; it can list an honest member as REVOKED (cutoff 0: that joiner rejects all of that member's events for good, `SecurityR2Test`), as LEFT, or leave members out; it names each running outing's starter. Only that joiner is affected; the others' folds are unaffected. Fixing it means binding the group id to the creator's key (for example `groupId = H(organizerSignPub || salt)`) and proving organizer transfers from it, a protocol change. **Open: the owner decides (possible future design change).**
- **R3, organizer transfer: superseded by section 16** (group-orgs). Roles change by `Role` events judged against their own causal past; a demoted organizer's later events are invalid. The legacy `OrganizerTransfer` is never written and is ignored. Residual: an organizer can under-declare its past (`seen`), i.e. claim it acted before it learnt of its demotion; organizers are trusted with removal anyway, and a removed one is cut off by the removal's cutoff like anybody.
- **R4, summaries are unsigned.** A linked member can claim to hold seqs it does not have. Effects are bounded: this phone's own counter moves at most 1 000 000 above the reservation it had when the first report of that stream arrived in this run (R7, `bumpSeqFloor`; round 2: the bound used to be measured from the reservation the previous forged report had just raised, so repeating the report walked the counter towards 2^40, where every peer rejects the phone's envelopes and an organizer could no longer write a `Revoke`), and the "N missing" sync indicator can be inflated (cosmetic). Signing summaries would cost an ECDSA signature every 60 s per link for no data-safety gain.
- **R5, the confirmation code is 4 digits.** A stranger who photographed the QR and races the real joiner gets through only if nobody compares the codes and the 1 in 10 000 guess matches (decision D-2.3, 2.3).
- **R6, no forward secrecy** for link frames (static-static ECDH plus fresh nonces) or for scope keys; there is per-outing key isolation and rekey on removal (2.1).
- **R2, R7, R8, C3 were fixed** (typed-code void keeps the QR, bounded counter bumps and seq bound, decline under the engine lock with the same request check as approve, caps on every type); see 2.3, 4.6 and the round-1 fix report.
- **Outing end is decided locally by each phone.** An outing ends when every active member wrote `OutingLeave`, after 12 h without events (engine time), or on dissolve; it is re-evaluated when an `OutingLeave` arrives, so a final `MemberLeft` alone does not end it, and the 12 h auto-close can differ between phones. Phones may therefore show the same outing as running and ended for a while; sync is unaffected (ended outings still sync edits, 15.2).
- **Wall-clock hints.** Hints rotate with a 6 h wall-clock bucket and receivers accept buckets -1..+1, so a phone whose clock is more than about 6 to 12 h off cannot discover or be discovered by the others (links that exist survive, timers run on engine time). The UI's clock-offset display is the only help.
- **Removal is final per identity.** A removed member can come back only with a new identity (resetting group data on that phone) and a normal invitation. A stale inviter that has the new key but has not yet received the `Revoke` (both come from the organizer, `Revoke` first in its stream) could still welcome the removed member; the welcome then carries keys the organizer rotated away from it, and the organizer's fold, which every other phone shares, keeps the member removed. Accepted: the window closes as soon as the inviter syncs the organizer's stream. More generally (round 2), any member that has not yet received the `Revoke` still links with the removed member and syncs it what it writes under keys the removed member holds. **Ended outings are never rekeyed** (`rekeyL` rotates the control key and running outings only), while edits and withdrawals of finds still go into ended outings (15.2): a removed or departed member keeps the key of every outing it took part in, so such later edits are readable by it if it ever obtains the envelopes (from a stale peer, as above; a removed member cannot link to an up-to-date one).
- **A member can withdraw another member's shared find** (round 2). A find uuid is visible to the whole group, and a uuid claimed by two writers is withdrawn everywhere (4.1, `recomputeFind`), because no order-free rule can tell the owner from a copycat. So a malicious member can censor any shared find group-wide (and block public sharing of copies others kept of it); it can never take the find over or make it publishable (`SecurityR1Test`, `SecurityR2Test`).
- **Radio-range denial of service.** Anyone who sees the advertised join hint can burn the typed code (2.3), and anyone on the same LAN can occupy the transport's `maxPendingHellos` (8) slots for `helloTimeoutMs` (5 s) at a time; neither reveals anything. A QR hello with a bad MAC no longer holds the invite (round 2: it used to keep the real joiner out until the 60 s handshake timeout, again and again). A typed-code hello whose 32 bytes decode as a curve point still starts a PAKE run and holds the invite until the confirmation fails or the 60 s timeout; each such run counts as one of the 3 tries, so a stranger can keep the QR path waiting for about 3 x 60 s per invite before the typed code is void and its hellos are answered at once. Jamming the radio is out of scope anyway.
- **When the organizer leaves, nobody rotates the control key** (round 2; **resolved by group-orgs, 16.4**: an organizer can leave only while another organizer exists, and any organizer rotates; the text below describes the old behaviour). Only the organizer rekeys, there is no transfer path (R3), and the app lets an organizer leave. The ex-organizer keeps the current control key with no expiry: it can compute the group's advertised hints and member hints (who of the group is in range), and phones still dial it (a LEFT member's member hint resolves) with a hello sealed under that key, so it learns their member ids; presence sealed under that key reaches it from any stale peer that still links it (`SecurityR2Test.whenTheOrganizerLeavesNobodyRotatesTheControlKey`). Its later `Revoke`, `Dissolve` and `KeyUpdate` are ignored (2.4). Options: offer only *Dissolve* to an organizer (no leave), or implement `OrganizerTransfer` and have the new organizer rotate.
- **A removed member can see who of the group is in range** (group-orgs: an advert of an older control generation is dialled only for an active member not known to hold the current key, i.e. one that may be stranded; when phones take turns advertising an older generation (16.3) they send a random member hint on any generation a departed member may hold, so a listener with the old key resolves nobody. Residual: a removed member can still bait a dial by advertising an old generation (with a stranded member's hint, or an unresolvable one), and phones that are themselves missing somebody dial it and send a hello it can open: it learns that this phone is near. Phones with nobody missing never dial such an advert). Old text: until the control key has been rotated once more after the rotation its removal caused: hellos are accepted for the two newest control generations (so a member stranded on the previous key can still link), and a phone that discovers an advert with the previous generation's hint dials it and sends its sealed hello (member id, endorsement), which the removed member can open. It learns that a given member is near, nothing else (the responder answers only active members). A fix would resolve the advertised member hint with the advertised generation's key and dial an old-generation hint only for a known active member.
- **An older build (envelope v2) still gets re-offers** of what it cannot read, with a back-off of 5 min doubling to 60 min per link. Removing it needs a version field in the hello or the summary. Pre-release: every phone must run the same build (the Welcome layout also changed in this pass).
- **Storage caps count envelopes, not bytes** (C3): a malicious member can still make each phone store up to the per-type caps of 32 kB envelopes (4.6); a byte budget per stream is a possible refinement.
- **Dissolve and leave are handed on, then the keys go.** The organizer's own `Dissolved` keeps the control key and a minimal link like a leave (`GroupSummary.leaving`) until a peer holds it or 10 min pass (`leaveLingerMs`); a dissolve nobody heard of within that time stays unknown to the others until they meet a member who has it. `GroupSummary.left` says the group is no longer a working group here (handed on, dissolved elsewhere, or removed).
- **The simulator is more lenient than the radios.** `SimNetwork` models the Nearby (4) and LAN (12) link caps and the transports' connect back-off (2 s doubling to 60 s, reset after 10 s healthy), and since round 2 duty-cycled discovery, half-open links, back-pressure and connection setup latency (2.8); `-Dgroup.sim.lenient=1` switches all of them off. Still not modelled: radio range changing continuously, Bluetooth/Wi-Fi medium upgrades, a receiver slower than its link. It is *more* adversarial than TCP and Nearby in one way: it reorders frames within a link.

- **Several organizers (group-orgs, section 16), accepted limits.**
  - An organizer can under-declare its past (`seen`): it can claim to have acted before it learnt of its demotion. Organizers are trusted with removal anyway; a removed organizer is cut off by its removal's cutoff like any member.
  - An honest organizer's action written at the same time as its own demotion and removal elsewhere, beyond the remover's cutoff of its log, is dropped where the removal is known; a phone that had already applied it (a purge it caused) does not get the purged rows back.
  - **A key generation of a removed organizer beyond its cutoff is dead** (group-decisions, random seed 1954). An organizer that rotates while it is being demoted and removed elsewhere writes a key update beyond the removal's cutoff; every phone that knows the removal drops that update, and phones that never received it cannot get it (rejected rows are not relayed). Members linked to the organizer may have adopted that generation and written under it. Such a generation is now recognised alike on every phone (`GroupEngine.deadGen`: its tag is that of exactly one member, that member is removed with a cutoff the removal **lists** for that scope, the phone holds its log of the scope up to that cutoff without a gap, and no key update of the generation is in it; an unlisted scope, an outing the remover never held, reads as cutoff 0 but never makes a generation dead, so members keep what they wrote there, `GroupDecisionsTest.removingAnOrganizerKeepsTheGenerationsItCreatedInOutingsTheRemoverNeverHeld`): envelopes under it are refused for good (no endless re-offers), and a phone that adopted it drops the key and turns what it holds under it, its own events included, into rejected rows. Accepted loss: what members wrote under that generation before they heard of the removal (the removed member holds that key anyway); a member's own survey stays in its local session.
  - **A member invited back while someone else joins (group-decisions, fixed; random seeds 660, 681).** A joiner whose inviter had not yet heard that a member who left was invited back is seeded with that member as LEFT, and the re-admission, written under a key generation the joiner never gets, never counted on its phone. Where an organizer counted the member gone while another phone counted it back and granted it every new key, the organizer rotated on every tick (681: about 2 500 key updates). Fixed in three parts: (1) `Endorse` is written in the clear from v5 (roster data, like the other membership events, decision 5), so every member reads every re-admission; (2) the seed's "left" bar (an endorsement above the joiner's own) applies only while the member's own `MemberLeft` is not here, after which the leave is judged like on every other phone; (3) a re-admission is also judged by the endorsement's causal past: an endorsement whose `seen` holds the member's latest leave re-admits it whatever the clocks say (the hlc rule stays for older endorsements and an inviter that had not heard of the leave). Safety net (`GroupEngine.updateExcluded`): a phone never grants a key generation to a member that the generation's own key update left out while its causal past held that member's latest leave and every endorsement that could bring it back (its writer knew all this phone knows), so a disagreement can no longer turn into a rotation loop, and the member that rotation excluded never gets the key; a re-admission the writer had not seen still gets its grant. "In its past" is read from the update's `seen` only, never from its writer's own lower seqs: an inviter's endorsement is prepared at the approval and stored only at the joiner's acknowledgement, so an update written in between may sit above it without having folded it (seeds 1814, 1945, where the net withheld the key from a member just invited back). `ReadmissionAfterRotationTest`; `RandomSimTest.regressionSeedsOfGroupDecisions` (660, 681, 1814, 1945, 1954).
  - My own removal is judged at once on what my phone holds (the remover cuts the link right after handing over the news), so a demoted organizer could make one phone believe it was removed.
  - Two organizers whose member ids share their first two bytes (1 in 65 536) and who rotate keys at the same moment apart would write the same generation with two keys; members holding the other key cannot read what was written under the first until the next rotation.
  - The zero-organizer fallback (smallest member id, 16.2; accepted by the owner) and the joiner's seed (it trusts its inviter's view of the organizers, R1, also when it judges its own history window, 16.5).
  - History sharing (group-decisions): a new member sees of outings outside its window only what 2.1 lists (that they exist, who started them and roughly when, who was given their key, how much was written), never their name, exact start or content. The roster's history is readable to every member (decision 5, 2.1).
  - History from before the admission only by organizers (16.5) holds against honest phones and against a member's forged bundles and grants sent to a newcomer it did **not** admit itself. The new member judges its own inviter by its Welcome (R1): an inviter running a modified build can name itself organizer in the Welcome roster, or list ended outings as running in it, and so hand its own joiner older outings (as it could always hand over a trip file). Closing that needs the R1 redesign. Other phones never extend such a window: they judge the endorsement by its causal past. A window written by a non-organizer counts as "from now on": no earlier than the endorsement's hybrid time less 65 minutes (the most an approver lifts its clock).

### 2.8 Protocol verification, round 2 (group-r2-protocol)
Changed (each with a test in `ProtocolR2Test`, `ConcurrentOutingsTest` or `RandomSimTest.regressionSeedsOfRound2`):
- **Member cap (D9) counts members who are in the group now.** The fold used to count everyone ever endorsed, so a group that had had 8 members could never be joined again (the inviter still approved and handed over keys), and a joiner's Welcome seed of departed members crowded out its own endorsement. A phone whose own endorsement no longer counts (two members admitted somebody at once at the cap) treats itself as removed.
- **Hints of every held control generation are accepted**, not only the two newest, and a discovered member hint is checked with the key of the advertised hint's generation: a member away for two rekeys was never found again.
- **A member missing for long is given a slot.** When every link slot is taken and a participant (or, outside an outing, any member) has been neither linked nor heard of for 10 minutes, the oldest link is rotated out every 10 minutes: an organizer that rekeyed while away from everyone advertises a hint the others cannot recognise, and only it can dial. Link rotation for a discovered member now frees the slot for the waiting member unheard of the longest and reserves it for 20 s (this phone dials it; other members' hellos into that slot are refused): in a star around one phone at the cap the same members used to wait for an hour.
- **Key grants are re-read at start-up** (they were memory-only: every restart wrote the same grant again, and a grant applied before its `KeyUpdate` was lost). A hole between held key generations whose `KeyUpdate` is here and wraps nothing for this phone is unreadable for good (recorded like a rejection, no endless re-offers).
- **Peers' claims are bounded**: summary, ack and compaction-marker streams of non-members are ignored (a peer could grow a session's memory without limit); the seq-floor bump is measured from the reservation the run started with (a repeated forged summary ratcheted the counter towards 2^40; fixed in the same pass by the security review).
- **Re-admission and clocks.** An inviter asked to admit somebody already on its roster lifts its hybrid clock by the tolerated skew (5 min) before endorsing, since it may not have the leave yet; a member it has as gone may prove a re-admission with the endorsement in its link hello. Accepted limit: a leave written by a phone whose clock ran more than about 5 min ahead and that the inviter had not heard of can still outweigh the endorsement; the member then shows as gone and is invited again by any member that has its leave. Fixing it needs the joiner's clock in the join request (pairing, open).
- **`left` survives a restart** (no control key = not a working group; it used to require `dissolved`), and `GroupSummary.active` says whether this phone is an active member of a working group.
- **Connection timers run on engine time** (a connection that never said hello held a link slot for hours after the clock was set back).
- **Concurrent outings.** A group may run several outings at once (a split group). An outing ends when every participant (a member who started it, joined it or wrote its own events into it; key material does not count) left (it used to wait for every member of the group, so the other part's outing ran on for 12 h); its end time is the last leave's own time, the same on every phone. One phone takes part in one outing: starting or joining one leaves the other. A member who joined the group while an outing ran out of its inviter's reach gets that outing's first key by a grant (in the control log) from the organizer, also after the outing ended if it was admitted before the end. Outings are ordered by (start, id) everywhere; `GroupSummary.runningOutings` lists every running outing.
- **Simulator** (on by default, `-Dgroup.sim.lenient=1` turns them off): discovery follows the duty mode, links lost to the radio or a crashed peer are half-open for up to 30 s on each side, 64-frame back-pressure with a 5 s drain timeout, connection setup latency (Nearby 0.5 to 3 s) counting against the cap. `RandomSimTest` has a third random stream: up to 8 members (a ninth refused), members cut off while the organizer rekeys twice, and a member who left being invited back.

## 3. Transport

### 3.1 Abstraction
`GroupTransport` delivers opaque byte frames between *links* and knows nothing about groups, keys or events (interfaces in section 6.3). Authentication and encryption are above it, so every transport (Nearby, LAN, later Wi-Fi Aware, and the in-memory simulator) is interchangeable and relay works across mixed transports (a phone on Nearby and a laptop-style LAN peer in a test).

Link frame (implemented): `[u8 type][8B tag][varint len][body]`, where tag is the group's rotating hint fixed at hello (this replaces the `u8 groupIdx`; a phone in two groups runs one session per group over the connection); max frame 32 000 bytes (Nearby `MAX_BYTES_DATA_SIZE` is 32 768), larger blobs are chunked at the sync layer (not via Nearby FILE payloads, so the LAN and simulator behave identically).

### 3.2 NearbyConnectionsTransport (`:core:group-transport-nearby`, `play-services-nearby`)
| Choice | Decision | Why |
|---|---|---|
| Strategy | **P2P_CLUSTER** | M-to-N: every member advertises and discovers, links form wherever members are near each other. P2P_STAR needs a hub: the person who walks away or whose phone dies kills the topology, and the hub model contradicts "no admin". Cluster is also the one that uses Bluetooth/BLE without forcing a Wi-Fi hotspot. |
| serviceId | `app.fieldtick.group` (fixed) | Allows discovery filtering by the library; the group is identified by the endpoint name instead. |
| endpointName | `[u8 v=1][8B hint][4B memberHint]` (13 bytes, binary) | `hint = HMAC(CK, "hint"||bucket)[0..8)` with `bucket = floor(utcMs / 6h)`; receivers try buckets -1,0,+1. Strangers see an opaque tag, no group id, no name. `memberHint` = `HMAC(CK, "mh"||memberId||bucket)[0..4)` (revised after review: a static first-4-bytes-of-memberId would be a permanent tracking tag across groups and days; with the rotating form receivers compute it for each roster member and bucket to skip dialling oneself and to choose who connects, below). |
| Who dials | The member whose memberId is lexicographically smaller requests the connection; the other accepts. Prevents double connections when both discover each other. |
| Accept | Auto-accept only if `hint` matches one of our groups with an active outing (or the join flow); authenticationDigits ignored outside join (authentication is ours, section 3.4). |
| Link limit | at most 4 simultaneous links per phone (Nearby is reliable at about 3-4 in cluster mode); extra candidates are dropped, preferring members we have no path to. |
| Payloads | `Payload.fromBytes` only. Treated as unordered and possibly dropped; everything above is idempotent. |
| Low power | Use the low-power advertise/discover options while no bulk transfer is needed; a thumbnail or large catch-up calls `requestBandwidthUpgrade`. Revised after review: Google documents Cluster as the lower-bandwidth strategy and states no per-medium numbers, so do not assume throughput. Budget for a BLE-class link of about 5-20 kB/s: a 10 000-event catch-up (~1.8 MB) would take minutes, so the late-joiner path relies on `TrackSummary` and the P0-P2 classes first (4.9), and the 30 s catch-up gate in 4.2 applies to CPU, not radio time. Link cap and throughput are field-test items (9.5), not assumptions. |
| Range | Honest wording in the UI: roughly 30-100 m between phones in the open, less in forest; the mesh extends this by hops; members out of range catch up when they meet again (store-and-forward). It is not a long-range radio. |

Permissions (Play build, minSdk 31):

| API | Permissions (runtime unless noted) |
|---|---|
| 31-32 | (checked against Google's Nearby Connections get-started page) `BLUETOOTH_ADVERTISE`, `BLUETOOTH_CONNECT`, `BLUETOOTH_SCAN` (`neverForLocation`, already declared), `ACCESS_COARSE_LOCATION` + `ACCESS_FINE_LOCATION` (declared and requested already; Nearby refuses to advertise/discover without them on 31-32), normal: `ACCESS_WIFI_STATE`, `CHANGE_WIFI_STATE` |
| 33+ | `NEARBY_WIFI_DEVICES` (declare `usesPermissionFlags="neverForLocation"`), plus the three Bluetooth ones. Same "Nearby devices" runtime group the app already uses for detectors; no location permission is listed for 33+; `ACCESS_LOCAL_NETWORK` (API 37) is in the same NEARBY_DEVICES group but is **not** granted by holding the others: it must be requested (holding another permission of the group only means the user is not prompted again). Nearby itself does not need it (Play services does the radio work); the LAN transport does, so the group's permission request asks for it too (see 3.3). The Nearby API refuses to start if any required permission is missing, so the preflight must check the per-API set above, not one list |
Manifest additions: `BLUETOOTH_ADVERTISE`, `NEARBY_WIFI_DEVICES`, `CHANGE_WIFI_STATE`, `maxSdkVersion` where applicable. Requested only when the user creates/joins a group (rationale screen, `docs/PERMISSIONS.md` + `docs/permissions.rationale.json` entries; the generated docs must pass `checkDocs`). No background location is needed (the location FGS is started while the app is visible, as today).

### 3.3 LanTransport (`:core:group-transport-lan`, pure Kotlin + `android.net.nsd`)
Same Wi-Fi, a phone hotspot, or two emulators. NSD service type `_fieldtick-grp._tcp`, instance name = `ft-<hint8hex>` (same rotating hint, no names). TCP, one socket per link, frames as in 3.1, no TLS (the link layer authenticates and AES-GCMs everything; avoiding certificate handling keeps it small and identical across transports). The listening port is ephemeral and published through NSD (and in the invite for the join flow). `ACCESS_LOCAL_NETWORK` (API 37) is already declared. Sockets bound to the Wi-Fi/hotspot `Network` when present.
Why it matters: (a) it is how two emulators test the whole stack (section 9.3), (b) it is the fallback on phones without Google Play services Nearby (GrapheneOS users: the sandboxed Play services do not reliably support Nearby, which makes this the **primary** transport for part of the audience; see risk R1), (c) a group of friends in a hut or car can use one phone's hotspot. Emulator/test mode adds a manual `host:port` connect. Hotspot details (which interfaces, socket binding per destination, the unicast probe that does not need mDNS or multicast, the Android 17 local network permission) are in 13.3. Revised after review: (1) `NsdManager.resolveService` is single-flight and flaky before API 34 (FAILURE_ALREADY_ACTIVE); the wrapper serialises resolves with a queue and retries, and a UDP-multicast beacon (needs a `MulticastLock`) is the fallback discovery; (2) public/guest APs often enable client isolation, so the UI says "works on a phone hotspot or a home Wi-Fi without client isolation" and does not promise more; (3) the listening port is ephemeral in production but a **fixed debug port** in test mode, and either side may dial in manual mode (the "smaller memberId dials" rule only applies to auto-discovery); (4) the sockets are bound to the hotspot/Wi-Fi `Network`.

### 3.4 Link layer (above every transport, in `:core:group`)
Each link runs `LinkSession`, a state machine independent of the transport:

```
            transport up                 LinkHello sent/received            auth ok
 CLOSED ─────────────────► OPEN ─────────────────────────────► AUTHENTICATING ─────────► SYNCING
   ▲                          │ timeout 10 s / bad hello                │ fail                │ summaries exchanged,
   │ transport down /         ▼                                         ▼                     ▼ backlog drained
   └────── backoff ◄──────  FAILED ◄─────────────────────────────────  (reason)            LIVE ──► (idle, heartbeat 20 s; 3 missed = CLOSED)
```
- `LinkHello { u8 v, 8B hint, memberId, 16B nonceA, optional endorsement }`; `LinkAuth { sig = ECDSA(sign, "ft.link.v1"||nonceA||nonceB||memberIdA||memberIdB) , 16B nonceB }`. Both sides verify the peer is a valid member of the group (roster) and the signature. Then `linkKey = HKDF(CK or OK as available, salt=nonceA||nonceB, info="ft.grp.link.v1")` for the frame AEAD; links are per group, a phone in two groups runs two link sessions over one transport connection (frame carries `u8 groupIdx` after auth).
- Reconnection: transports redial/rediscover with exponential backoff 2 s .. 60 s, jitter. A new link always starts at SYNCING (anti-entropy), so a reconnect after seconds or hours is the same code path.

### 3.5 Mesh relay (store-and-forward)
- Topology: arbitrary graph of up to 4 links per phone. Every applied foreign envelope is forwarded to all other links whose known `peerHave` lacks it (flood with duplicate suppression by (stream, seq)). Presence is flooded the same way with hop limit 3.
- A member who is not currently reachable by anybody receives the missing events through anti-entropy the next time **any** link to **any** member forms, even if the author is not there: relays hold every envelope they have applied (signed, so integrity is end-to-end).
- Bridge case: A near B, B near C, A far from C: A's fixes reach C via B live (hop 2); if B leaves, C keeps what it has and will receive the rest when it meets A or B again.

### 3.6 Duty cycle and battery (runs inside the existing foreground service)
| Situation | Advertising | Discovery | Presence rate | Fix-log rate |
|---|---|---|---|---|
| Outing active, all *participants* linked (round-1 fix: members who did not join the outing do not count, see below) | low-power (BLE) | off | moving 5 s, stationary 30 s | moving: every 10 s or 15 m; stationary: 60 s |
| Outing active, a participant missing | low-power continuous | 8 s on / 22 s off (burst 8 s on / 7 s off during the first 90 s after a link drop) | same | same |
| Outing active, alone for > 10 min | low-power continuous | 8 s on / 52 s off | 60 s | as above |
| Screen on, Map or Group screen visible | as above | as above | moving 2 s | same |
| No outing | off | off | none | none |
| User paused sharing ("Ghost") | on (so relays and incoming data still work) | as above | none | none (own fixes not published) |
Who counts as missing (round-1 fix, `LinkManager.missingMembers`), while this phone takes part in an outing:
- **Participants** of that outing (it started it, wrote `OutingJoin` (type 25, written by `joinOuting`) or anything else into it, and has not written `OutingLeave` since) count when they are neither linked directly nor heard from (events or presence, relayed included) within the last 3 min since their last direct link dropped. With 5 or more phones and 4 links each not everybody can be linked to everybody; a participant reached through others is present. A member who did not join the outing never counts as a missing participant.
- Any missing participant: discovery as in the table (burst after a drop, duty, slow cycle when alone > 10 min).
- No participant missing, but a non-participant **not known to hold the current control key** (`GroupRuntime.memberGen`: it wrote, was endorsed or listed that generation in a summary) is unlinked, or every link slot is taken: the **slow cycle** (`ALONE`, 8 s on / 52 s off). The first case matters after a rekey: a member stranded on the old key cannot discover anyone (it does not know the new hint), so the others must still find it now and then. The second lets link rotation (3.4) find a phone that cannot get in at the cap.
- Otherwise low-power (advertising only).
`OutingJoin` carries nothing newer than envelope v2 and is written as v2, so an older build still relays it. With no outing (Group screen open, a leave or dissolve being handed on) every active member counts when not linked directly, as before. The LAN transport discovers 8 s on / 52 s off in `ALONE` too (it used to stop discovery there, so two LAN-only phones apart for 10 minutes never found each other again).

Targets, to be measured on the real phone (not claimed): extra drain with 3 friends linked at most +5 % battery per hour over a normal survey; with nobody near, at most +3 % per hour. If measured higher, reduce discovery duty first.
Foreground service: group sync is hosted by the existing `RadiacodeService` (types `connectedDevice|location|microphone`; `connectedDevice` already covers "network/Bluetooth link to an external device", which includes peers over Nearby/LAN). A member without a detector (an observer who only shares position) starts the service with `connectedDevice|location` only. Revised after review: `connectedDevice` is valid because the manifest holds `CHANGE_NETWORK_STATE`/`BLUETOOTH_*`/`CHANGE_WIFI_STATE`; location-type FGS cannot be started from the background, so the notification "Join" action opens the activity (which starts the service), it never starts the service from a receiver. Doze can suspend network for a stationary, screen-off phone: the service keeps its existing partial wake lock while an outing is active (measure; see 9.5). The Play Console foreground-service declaration text for `connectedDevice` must add one sentence: "also keeps a direct encrypted link to friends' phones during a user-started group outing". No new service type, no background location. The existing notification gets a second line "Group Hřebeny: 3 of 4 nearby".

## 4. Data and sync

### 4.1 Model: replicated append-only logs
- A **stream** = `(scopeId, memberId)`; its single writer is that member. Seq numbers `1, 2, 3, ...` per stream. Revised after review (the original "fill the gap with a Noop at the old seq" is unsafe: after a power loss an event that was already sent to a peer can be missing from the local DB, and a different event at the same seq is both equivocation and GCM nonce reuse). New rule: the writer persists a **reserved high-water** `seqReserved = n + 64` (group DB `synchronous=FULL`, one small transaction per block) before using seqs `n+1..n+64`; after any restart the next seq is `seqReserved + 1`, and if it is greater than `lastStoredSeq + 1` the writer first writes `SeqSkip(from, to)` (type 21) declaring the hole. Receivers treat a `SeqSkip` range as known-empty in `have`. Also, on the first link after a restart the writer raises `nextSeq` above the highest seq any peer reports for its own stream (self-recovery from peers). The `Noop` type stays only for padding. Events are stored (durable) before they are sent.
- No two writers touch the same stream, so there are **no write conflicts**. State is a deterministic fold of the set of events, independent of arrival order: positions form a set, coverage cells a grow-only set, finds are folded per find in the owner's seq order, profile fields are last-writer-by-seq. This is what makes eventual convergence provable and testable (section 8).
- Edits of someone else's find are not allowed. "Edit after create" is therefore always same-stream and ordered by seq: no causal tracking beyond seq. Revised after review: relays can deliver `FindEdit`/`FindDelete` before the `Find`. Projections must therefore be recomputed **per find from all its events in seq order** (a `FindEdit`/`FindDelete` whose `Find` is missing is kept parked in the projection and applied when the `Find` arrives; a delete tombstone also blocks a late `Find`), never applied incrementally in arrival order. Same for profile fields. A property test inserts each stream's events in random order and must equal the in-order projection.

### 4.2 Envelope (what is stored, relayed and signed)
```
Envelope v1
  u8     version = 1
  u8     kind        0=event, 1=keyupdate(unencrypted body), 2=welcome (never relayed)
  16B    groupId
  16B    scopeId     (groupId for control scope, outingId otherwise)
  u32    gen         key generation
  16B    memberId    writer
  varint seq
  u8     type        (table 4.3)
  varint hlcMs       hybrid logical clock (>= wall ms, monotone per writer)
  varint ctLen
  ctLen  ciphertext  AES-GCM(subkey, nonce(seq), plaintext = payload, aad = header bytes above)
  64B    signature   ECDSA over header||ciphertext
```
Overhead about 150 bytes; a position fix (about 28-byte payload) is about 180 bytes. Per member per 8 h at 1 fix / 10 s: about 520 kB. Verification cost: budget 2 ms/event in software ECDSA (acceptance gate: >= 500 verifies/s on a Pixel-class phone; late-joiner catch-up of 10 000 events must not exceed 30 s of background CPU; batch verification on a worker thread, UI never blocked).

### 4.3 Event types (payloads are varint/binary, little-endian floats avoided: ints scaled)
| type | name | scope | payload | Priority |
|---|---|---|---|---|
| 1 | MemberProfile | control | name, colour ARGB, appVersion, capabilities bitmap (hasDetector, canShareThumbs) | P1 |
| 2 | Endorse | control | subjectMemberId, signPub, agreePub, name, colour, role; v4: `historyFrom` (16.5); v5: the writer's causal past `seen` (16.2), so every phone judges whether its writer was an organizer where it wrote it and whether it re-admits a member who left (2.7); written in the clear (kind 1) from v5 | P0 |
| 3 | Revoke | control | subjectMemberId, reason(code), cutoff per stream | P0 |
| 4 | KeyUpdate | control/outing | scopeId, newGen, wraps[(memberId, 65B ephPub, 12B nonce, 48B sealedKey)] (envelope kind 1) | P0 |
| 5 | OutingStart | control | outingId, name, startMs, keyCheck, wraps for OK gen 0. Round 2: `outingId = SHA-256("ft.grp.outing.v1" ‖ groupId ‖ starter ‖ keyCheck ‖ u64 startMs)[0..16)`, checked on receipt; a claim that does not match is ignored (a member copying another's outing id with a key of its own used to split the group on the outing key, first arrival winning). **v5 (group-decisions):** payload `outingId, keyCheck, wraps, sealedMeta` with `sealedMeta = nonce12 ‖ AES-GCM(HKDF(OK gen 0, "ft.grp.outmeta.v1"), aad = "ft.grp.outmeta.v1" ‖ groupId ‖ outingId ‖ starter, name ‖ startMs)` (random nonce, its own subkey, 2.2), and `outingId = SHA-256("ft.grp.outing.v2" ‖ groupId ‖ starter ‖ keyCheck)[0..16)`, checkable before the outing key is held. Only holders of the outing's key read its name and start; a v4 start (name in the clear, old id) is still read from stored logs | P0 |
| 6 | OutingLeave | outing | reason(done/paused) | P1 |
| 7 | OrganizerTransfer / Dissolve / Leave | control | new organizer id / none / none | P0 |
| 10 | Fix | outing | latE7 i32, lonE7 i32, accDm u16, altDm i16?, tMs, doseNSvH varint, cps varint (both optional), speedCmS u16?, hdg u16? | P3 |
| 11 | TrackSummary | outing | simplified polyline (Douglas-Peucker, <= 2000 pts, delta varints) covering fix seq range [a,b] | P3 |
| 12 | Find | outing | findUuid(16B), tMs, lat/lon, accDm, name, note, peakDoseNSvH, peakCps, ratio?, bandCode, photoBlobs[(blobId,sha256,size)], v3: flags u8 (bit 0 publishable, section 15.1) | P1 |
| 13 | FindEdit | outing | findUuid, changed fields (name, note, photos; v3: publishable, flag bit 8) | P1 |
| 14 | FindDelete | outing | findUuid (tombstone: recipients remove the display copy; copies a friend already saved to their own finds are theirs and stay) | P1 |
| 15 | Alarm | outing | level, tMs, lat/lon?, doseNSvH, kind(dose/ratio/hotspot) | P0 |
| 16 | AlarmClear | outing | refers to Alarm seq | P2 |
| 17 | CoverageCells | outing | gridId (string, e.g. `wm-z21`), z, base(x,y), varint deltas | P2 |
| 18 | SweepPlan | outing | planId, area (polygon), spacingM, bearingDeg, line count, params | P2 |
| 19 | SweepClaim | outing | planId, lineIndex, claim/release | P2 |
| 20 | DetectorInfo | outing | model name only (no serial), optional | P3 |
| 21 | SeqSkip | any | from, to (seq hole declared by the writer after a crash) | P0 |
| 22 | KeyGrant | control/outing | scopeId, gen, subjectMemberId, wrap (2.4). group-decisions: a grant of an outing the subject holds no key of and that started before the subject's history window counts only when its writer is or was an organizer (16.5) | P0 |
| 25 | OutingJoin | outing | empty (round-1 fix: "I take part", for the discovery duty of 3.6; written as envelope v2) | P1 |
| 99 | Noop | any | padding | P4 |
Unknown types are stored and relayed but not interpreted (forward compatibility); version bumps in the envelope break only the unknown-version case, which is relayed opaquely when the header parses.
Photo thumbnails (optional, per find): not events; the `Find` payload lists `photoBlobs`; bytes are fetched with `BlobRequest/BlobChunk` link messages (section 4.7), at most 256 px long edge, JPEG q75, EXIF/XMP stripped with the existing `TripJpeg`, encrypted under the outing key, off by default on metered/low-power links.

### 4.4 Version vectors and anti-entropy
Per stream a peer keeps `have` as a sorted list of closed seq ranges (normally one range `[1..n]`; gaps appear only through out-of-order relay) plus `compactedBelow` (4.6).
```
Summary { groupIdx, scopeEntries: [ { scopeId, gen, streams: [ { memberId, ranges: [(from,to)], compactedBelow } ] } ] }
```
Only scopes for which we hold a key are listed (a late joiner never asks for events it could not decrypt). Peer sends its `Summary` immediately after auth and then every 60 s while LIVE (repair), or after 20 new foreign events (whichever first).

On receiving `Summary` S from peer P (both sides do this symmetrically):
1. Update `peerHave[P] := S`.
2. For each stream, `toSend = myHave - S.have`, minus ranges I only hold as compacted rows (for those a `CompactedMarker` goes instead, once per link). Round-1 fix (security C1): a received marker never enters `have`. Any member could announce another member's range "compacted" (a summary spans that writer's finds and alarms too), and the receiver then never accepted those events again (an envelope arriving anyway was stored but not applied). A marker is now only a known-empty note for the sync status, counted where a `TrackSummary` of the stream's own writer covers it; a peer that holds the real envelopes still sends them and they are applied. An envelope whose seq `have` already counts but which has no row goes through every check and is applied (defensive, cannot happen any more). Order the work queue by priority class (P0 control/alarms first, then P1 finds, P2 coverage/sweep, P3 fixes newest-first then older, P4 rest) and within a class by (outing recency, member round-robin) for fairness.
3. Send `EnvelopeBatch { envelopes[] }` frames up to 24 000 bytes, at most 4 unacknowledged batches per link (credit window); `BatchAck { batchId, applied: ranges }` advances `peerHave` and the window. If P2 and P3 backlog exceeds a time budget (e.g. 60 s at link speed), P3 older-than-1-h fixes are deferred to idle time so live data is never starved (backpressure by priority).
4. On apply: reject if group/scope unknown, gen unknown (park up to 1 000 envelopes or 5 MB per scope, retry on key arrival), signature bad, writer not valid or beyond revocation cutoff, or ciphertext fails; otherwise insert `(scope, member, seq)` idempotently (INSERT OR IGNORE; if the row exists with a different hash: equivocation flag). Then update projections (4.5), fire UI flows, forward to other links lacking it (3.5).
5. Own new events: committed to the store first (durable), then pushed live to all LIVE links with no wait for the summary round trip.
6. **Rejected ranges (added after review).** Anything rejected permanently (over a retention cap, beyond a revocation cutoff, out-of-window time, equivocation loser, unknown event version) is recorded as `rejected` in the receiver's `have` and returned in `BatchAck { applied, rejected }`; the sender adds both to `peerHave`. Without this a peer would re-offer the same envelopes in every 60 s summary forever and "no unsent differences remain" would never hold. Parked envelopes (unknown gen) are NOT added to `have`, so they are re-requested after the key arrives; the park buffer evicts oldest first and the overflow is simply re-requested later.
7. `have` is cached in memory per stream and updated incrementally (not recomputed by a table scan every 60 s).

Convergence argument (also the property under test; scope: events not compacted or rejected, Revoke purges excepted, which converge by the same rules): each node's event set only grows; every node's `Summary` periodically reaches each neighbour; a neighbour sends anything it holds that the node lacks; the graph is connected over time (mobility) so every event reaches every key-holding node; the folds are order-independent. Termination: no unsent differences remain => no traffic besides heartbeats.

### 4.5 Live positions: ephemeral channel vs durable track
- `Presence { memberId, pSeq (revised after review: the writer's persisted HLC high-water, so it is monotone across restarts; the old "resets per boot" form let a relay replay an old boot's higher pSeq), tMs, lat, lon, accM, speed?, hdg?, doseNSvH?, batPct?, linkedDetector bool, sharingState }` encrypted under the control key (AES-GCM, subkey of CK, random nonce), signed, **not stored** (only kept in memory as `latest[member]`, latest `pSeq` wins), flooded with TTL 3, dropped if older than the held one. The map shows a presence marker; staleness is by **receive time** (`lastHeardMs`), not the sender's clock.
- `Fix` events are the durable track (adaptive: 10 s / 15 m moving, 60 s stationary) and also feed `latest` if newer than the presence. After a long disconnection the catch-up through `Fix` events rebuilds the track on the map; the marker jumps to the newest `Presence` or newest `Fix` by `hlcMs`.
- Presence of a member we last heard directly vs through a relay is shown the same ("seen 40 s ago"); a "via <name>" detail is available in the callout.

### 4.6 Retention and compaction
- Bounds per outing per member: 50 000 `Fix`, 5 000 finds, 10 000 coverage events (rejected beyond; protects storage from a buggy/malicious peer). Per envelope max 32 kB. Round-1 fix (C3): every other type is capped per member, per scope, per type too (`Limits`): `FindEdit` 5 000, `FindDelete` 5 000, `TrackSummary`/`OutingLeave`/`OutingJoin` 500, `Profile`/`DetectorInfo` 2 000, `Endorse`/`OutingStart`/membership 1 000, `KeyGrant`/`KeyUpdate`/`Revoke` 5 000, `SeqSkip` 100 000, alarms 2 000, `Noop` 100, and 500 for all type numbers this build does not know together. A payload of a known type that does not decode is rejected (it used to be stored as an opaque unknown event). Envelopes with a seq at or above 2^40 are rejected (R7). The caps bound counts, not bytes: each envelope is at most 32 kB, so the worst case one malicious member can make every phone store is caps x 32 kB per outing, dominated by the `Fix` and coverage caps the design already had (about 1.9 GB at the absolute limit, far beyond any honest writer); a per-stream byte budget would tighten this and is left for later (2.7).
- Compaction runs locally after an outing ended + 24 h (or on user "Free space"): `Fix` payloads (`bytes` set to NULL, row, hash and seq kept so `have` stays derivable) are dropped from `group_events`, keeping `group_track_points` projection (already downsampled to <= 1 point/5 s). A member writes a `TrackSummary` at `OutingLeave`; once any node holds the summary, the covered `Fix` payloads may be dropped and `compactedBelow` is advanced for that stream (the range stays in `have`, so peers do not re-request it; a peer asking for a compacted range gets a `CompactedMarker(range)` and treats it as known-but-empty). Compaction is local and deliberately not part of the convergence property: a compacting node and a non-compacting node differ in `group_track_points` until the peer applies the `TrackSummary` (a peer that asks for a compacted range gets the marker and uses the summary polyline). Only the stream's own writer can summarise its stream, so no node can compact another member's data on a forged summary. A late joiner therefore receives finds, coverage, summary tracks and current-outing live data in seconds, not thousands of fixes.
- **As implemented (round-1 fix, data X3; it used to run only for a dummy outing id).** The engine's tick runs `compactEnded` every hour of engine time: each outing that ended at least 24 h ago **by its wall-clock end** (`Outing.endMs`; a clock set a day ahead compacts early, which is local and loses nothing shown) has the `Fix` payloads dropped that a `TrackSummary` *of the stream's own writer* covers (`markCompacted(stream, toSeq + 1)`). Nothing else is compacted (finds, alarms, coverage, plans, summaries stay). Rows, hashes and seqs stay, so `have` is unchanged and nothing is re-requested; the track projection stays (a rebuild keeps points at or below `compactedBelow`). A stream already compacted up to its summary costs nothing on later runs; a fix stored below the compacted range later (late sync) is compacted on the next run. Because only the writer can summarise its stream, a phone whose outing ends here without its own leave (idle auto-close) writes its `TrackSummary` and `OutingLeave` first. `GroupRepository.compact(outing)` ("Free space") compacts one outing now, ended or not. Peers: a non-author that compacted answers a peer lacking the range with one marker per link; the peer shows the writer's summary polyline and counts the range as known-empty (`SyncStatus` complete). Scale: 8 members x 10 000 fixes in one ended outing are compacted in one pass (`GroupFixR1Test`). Streams of members who never wrote a summary (phone lost mid-outing) keep their fixes, bounded by the 50 000 cap.
- **Retention of compacted rows (round 2, coordinator decision).** A compacted row has no payload and is never sent to anyone (a peer gets a marker and the summary), yet it cost about 330 B for good (about 3.8 MB per 4 h outing of 8 members). Once an outing ended at least 24 h + 30 days ago (`GroupConfig.dropCompactedAfterMs`, wall-clock end), `compactEnded` deletes its compacted `Fix` rows (`GroupStore.dropCompacted`). First it writes, per stream, every seq this phone holds up to the compacted bound into a durable note (`group_kv` key `drop:<outing>`); the next load adds the note to the vector, so the seqs are still "had": nothing is asked for or offered again, markers still answer a peer that lacks them, and the sync status stays complete. Kept: the track projection (`group_track_points`), the summaries, finds, alarms, coverage, plans and every other event. Lost: only the per-event hash of those old fixes, i.e. detecting an equivocation about a position fix older than a month. Why 30 days is safe: relays already served a compacted range only as a marker (with the writer's summary), so deleting the rows changes nothing anyone can receive, also a new member given that outing by history sharing (16.5), which gets the markers and summaries like any late joiner; the 47-newest-outings summary window is unaffected (the note keeps the vector). A replayed old fix is stored again and compacted on the next run, then kept as one compacted row (not deleted again).
- **Projection rebuilds keep compacted points (round 2, data review).** A rebuild (start-up self-heal, revocation purge) deletes only the track points above each stream's compacted bound (and the synthetic summary points); it used to wipe the whole track and write the compacted points back at the end, so a kill in between lost them for good. The outing is marked dirty for the duration, so a rebuild killed half-way runs again at the next start (`ProtocolR2Test.aCrashDuringAProjectionRebuildKeepsTheCompactedTrack`).
- Group delete (user): removes all `group_*` rows and key files for that group; sessions the user recorded stay.

- Known gap (round 2, data review #12, owner decision pending): nothing removes a compacted row or an ended outing. Compaction drops payloads only; row, hash and keys stay (about 330 B per event after compaction) so `have` stays derivable. A per-group bound or a "delete ended outings older than N" step needs an engine decision.

### 4.7 Blobs (find thumbnails)
`BlobRequest { blobId, offset }` / `BlobChunk { blobId, offset, bytes<=24 000, last }` as ordinary link frames, resumable at any offset after a link drop, verified against the `sha256` in the `Find` event, cached in `noBackupFilesDir/group-blobs/<groupHex>/`. Fetched on demand when a find is opened (or prefetched on unmetered LAN/Wi-Fi upgrade), lowest priority, at most 20 MB per outing. Blob bytes are AES-GCM under the outing key with a nonce derived from `(blobId, offset)`.

### 4.8 Clock skew
Phones' clocks can be minutes apart. Rules: (1) all ordering for correctness uses (stream, seq) and the writer's `hlcMs`, never wall clocks across members; revised after review: `hlcMs` is a real hybrid clock (on receive `hlc = max(local, received clamped to now + 5 min)`), otherwise "latest SweepPlan by hlcMs" would let a phone whose wall clock is a day ahead win forever; (2) each link measures `offset ~= (peerSentAt - recvAt) + rtt/2` on `Heartbeat`; per member the median of the last 9 samples is kept as `clockOffsetMs` (smoothed, stored in `group_members`); (3) timelines that interleave members (Records combined view, elevation/dose chart overlays) display `t + clockOffsetMs`, raw `t` stays stored; (4) events with `tMs` more than 24 h in the future or 7 d in the past of the estimated writer time are accepted for sync but excluded from time-based views and flagged; (5) staleness uses local receive time.

### 4.9 App kill, restart, long disconnections, late joiners
| Case | Behaviour |
|---|---|
| App killed or phone rebooted mid-outing | All state is in Room (events, have-ranges derived from rows, pending outbox is just "events not yet in peerHave"). On start: `GroupSyncEngine.resume()` reloads the active outing, writes `Noop`s for any seq gap, re-opens transports if the survey service runs. The member's own session recovery is the existing crash-recovery path; `OutingLeave` is not written on a crash, so the outing stays open for that member until they re-enter or auto-close. |
| Link drop for seconds/minutes | Transport redials with backoff; the next SYNCING sends exactly the missing ranges. Presence goes grey ("40 s ago"), nothing is lost. |
| Hours offline (member walked out of range, phone off) | Their own log keeps growing locally; when any link to any member forms, summaries show a large difference both ways; both sides pull/push in priority order (alarms and finds first); the map track fills in progressively. Nothing is discarded because logs are append-only and bounded per outing. |
| Both ends offline at the same time for a long outing and never meet again | Whoever each of them meets carries the data (gossip). If they never meet and never share a peer, data stays local; the member can still share the outing later by a normal trip file (section 5.1). Stated in the UI as "synced with N of M members". |
| Late joiner | Gets keys for the running outings and the control scope, plus every generation of the ended outings inside the history window its approver chose (16.5), then pulls: P0 control, P1 finds, P2 coverage/plan, then `TrackSummary`s and the last 30 minutes of `Fix`, then the rest of `Fix` in background. |
| Same user installs on a new phone | New identity; must be re-invited; old identity is revoked by the organizer (or leaves). |

## 5. Integration

### 5.1 Sessions and Records
- Room v13: `sessions.groupOutingId TEXT NULL` (+ index), `finds` unchanged. A group outing is shown in Records as a normal session of the user, with a chip "Group: <name>, <n> people", and a "Group" tab in the session detail with: members and colours, combined map (each member's `group_track_points`, finds attributed "Alex"), per-member stats (distance, max dose, time), sync status ("complete", "3 members, 2 incomplete").
- Group data is stored in `group_*` tables, **not** mixed into the user's own `samples`/`finds` (no contamination of the finds leaderboard, exports or backups, same reasoning as trip-share's "rock measurements are not recreated"). The user's own track keeps being the local `samples` rows.
- "Keep Alex's finds / track": explicit per-find or per-member action. It writes ordinary `finds` / `sessions` rows through `TripRepository`-style merge with `originTripUuid = "group:<outingId>"` and `originLabel = "Alex"` (v8 columns, shown by the existing "From ..." badge), `isPrivate = true`, dedupe by the find's stable uuid. Nothing is copied automatically.
- Export / trip-share of an outing: the share sheet gets "Include the group's tracks and finds". It calls the existing `TripWriter` with one session per member (`sessions/<uuid>.json`, uuid = UUIDv5 of outingId+memberId, deterministic so re-import dedupes) and `finds.geojson`; a per-session `author` is an additive field the reader already ignores if unknown (to be confirmed in the TripArchive `unknown entries` test; a format-version bump is NOT needed). Positions exact or rounded exactly as today. No keys or memberIds in the file.
- Session start: if an outing is active, starting a local session shows once "Link to <outing>?"; ending the session writes `OutingLeave` (sharing stops) unless the user keeps sharing.

### 5.1a Outing archive and leaderboards
- **Boards** (`app.fieldtick.model.board.Leaderboards`, pure and shared by the outing view, the group view, the CSV and the image card): *Fair comparison*, *Most finds*, *Hottest find*, *Ground covered*, *Longest walk*. The fair board ranks each member by the best **ratio of a find's peak to the finder's own background** (`ratioMilli`, the same measure as the Finds leaderboard's "ratio" order; ties broken by peak dose rate). A ratio cancels detector sensitivity; counts per second are relative to the detector and are never ranked or exported, and the screen says so. Rock net dose rate (the Finds leaderboard's SCORE order) is not sent over the group wire, so it is not available for friends' finds. *Hottest find* ranks the peak dose rate (µSv/h) and is labelled as a reading, not a fair comparison.
- **Ties and gaps:** competition ranking (1, 1, 3). Members with no detector, no finds or no background reading stay listed, unranked, with the reason; a member without a detector still counts on walk and finds boards.
- **Privacy:** boards use only what members shared with the group (`group_finds`). The viewer's own Private finds of an outing (linked sessions) can be added on screen, marked "Your private find"; they are never in the archive, the CSV or the card (`LeaderboardCsv.render` refuses such a set).
- **Ground covered** is "first to cover" on the coverage grid (`group_coverage` keeps the first member per cell), converted to m² with `CoverageGrid.cellSizeM`. **Longest walk** is the longest single outing track (Records' speed filter).
- **Group view** merges all outings of the group (date range: all time, 30/90 days, this year, custom) and lists them; each entry opens the find (find detail when it is on this phone, otherwise the map) or, for a running outing, the member on the map.
- **Outing archive (Room v17 `outing_archives`):** group tables are scrubbed from backups, so the app keeps a separate, non-secret summary per outing in a normal table: display names, colours, the finds members shared (name, time, position, peak dose rate, ratio), per-member distance/duration/ground and a "has detector" flag. Group, outing and member ids are replaced by pseudonymous keys (`ArchiveKeys`: truncated SHA-256 with a purpose prefix, member keys scoped to the group), so the archive carries no id, key, event, photo or cps. `OutingArchiveKeeper` (app) writes it when an outing ends (and for any ended outing that has none); *Save results now* refreshes it on demand. Because it is in the database snapshot, **it is part of the normal backup ZIP and comes back on restore** (Share backup… / Save to… / automatic backup; syncing to Google Drive is the user sharing that ZIP), with friends' finds reduced to counts in the backup copy (section 2.6). `GroupDataGuard` still empties every `group_*` table; tests assert no raw group/outing/member id appears anywhere in the ZIP.
- **Export:** *Share as CSV* (all boards) and *Share as image* (the board on screen) go through the share sheet, so they can be saved to Drive or sent anywhere the user chooses.

### 5.2 Map
`GroupMapPlugin : MapOverlayPlugin` in `:feature:map` (it renders model objects from `:core:group` through a small `GroupMapState` interface so feature:map has no Nearby dependency):
- Member markers: SymbolLayer with pre-rendered bitmaps (like the find markers; the map style has no glyph font, so no text labels): disc in the member's colour, the initial inside, a heading wedge, a thin ring that becomes dashed after 2 min without news and the marker greys after 10 min ("last seen 12 min ago"), hidden after 60 min unless "show last known". Colour is never the only cue (initial + ring pattern).
- Tracks: one line layer per member in their colour; latest 500 points live, full history in Records.
- Finds from members: find marker shape per band as today with a ring in the member's colour; tap opens the existing find callout with "Alex" and **Keep** (copy to my finds) / **Navigate**.
- Callout for a member: name, last seen, dose rate, battery, distance + bearing from me, **Navigate to** (coverage-nav's `NavigateTo` target type `Member(memberId)`, live-updating) and **Ping**? (not in v1).
- Layers sheet: one "Group" switch (+ per-member visibility), remembered in `UiPrefs`.
- `schematic()` returns marks and lines so Roborazzi/README shots work without GL.
- Alarms from members: map marker flashes once; see 5.5.

### 5.3 Coverage and sweep (the coverage-nav feature, built next)
Contracts the coverage-nav agent implements against (defined in `:core:group`, section 6.5):
- Coverage is a **grow-only set of cells** on a named grid (`gridId`), so union across members is the natural merge and needs no coordination. The local coverage engine publishes its newly covered cells through `CoverageSink.publish(gridId, cells)`; group-core batches them into `CoverageCells` events (<= 1 per 20 s per member). Remote cells arrive via `CoverageSource.remoteCells(): Flow<RemoteCells(memberId, gridId, cells)>`. The helper draws "covered by me" vs "covered by <name>" (member colour at low opacity), and counts the union for "area covered".
- Sweep lines: a plan is a `SweepPlan` (polygon, spacing, bearing). Splitting among members is **deterministic and local**: `SweepSplit.assign(planLines, activeMembers): Map<MemberId, List<Int>>` sorts members by memberId and gives each a contiguous block of lines sized proportionally to the member's measured walking speed class (default equal), so every phone computes the same split from the same plan and roster with no negotiation. A member can `SweepClaim`/release a line to override (manual), claims win over the computed split. When a member is out of contact for > 10 min and has uncovered assigned lines, the rest see "Alex's lines are free" and the split is recomputed over active members (derived state, no events).
- The latest `SweepPlan` by (hlcMs, memberId) is the active plan of the outing.

### 5.4 Live screen
A small "Group" strip under the toolbar, visible only in an active outing: member chips (initial in colour, stale dot, distance), tap opens the map focused on that member. Collapsible; a row of at most 6 chips with "+n". Live screen reads `GroupRepository.presence`.

### 5.5 Alarms, notifications, watch
- Setting `group.notifyMemberAlarms` (default off, opt-in): a member's `Alarm` of level HIGH_ALARM or above shows a heads-up on its own channel "Friends' alarms" (`group_alarms`: high importance, sound and vibration, because a friend's high alarm nearby is a safety matter; the user can lower it in the system settings). Friends' finds have a separate, calmer channel (`group_finds`, default importance). The setting's text says so (round 2 fix: it used to promise "a quiet notification"): "Alex: High alarm near you (320 m)". Wording follows the Play audit: "High alarm", never "danger".
- `group.mirrorToWatch` (default off): forwards the same text to the watch through the existing `WatchPort.sendAlarm` with level NOTICE only (so a friend's alarm is never confused with your own).
- Group notifications: "Outing started", "Alex left", "Member needs rekey" (organizer). All user-visible strings en/cs/sk, formal "vy".
- Own alarms: the engine already produces `AlarmItem`; the group layer subscribes and writes an `Alarm` event (opt-out switch "Share my alarms with the group", default on while sharing).

### 5.6 Settings (SettingsRegistry descriptors; `generateDocs checkDocs` afterwards)
| key | type | default | where |
|---|---|---|---|
| `group.displayName` | string | "" | Group settings |
| `group.colour` | int | by palette | Group settings |
| `group.shareLocation` | bool | true while in an outing (ghost toggle) | Group screen |
| `group.sharePrecision` | enum EXACT / ABOUT_100M | EXACT | Group settings (reuses `CoordinateBlur`) |
| `group.autoShareFinds` | bool | true | Group settings; per-find visibility (Private / Group / Public) in find detail |
| `group.shareThumbnails` | bool | false | Group settings |
| `group.shareAlarms` | bool | true | Group settings |
| `group.notifyMemberAlarms` | bool | false | Group settings |
| `group.mirrorToWatch` | bool | false | Group settings |
| `group.transportNearby`, `group.transportLan` | bool | true, true | Group settings > Advanced |
| `group.showStaleMembers` | enum | 60 min | Map layer sheet |
Identity and keys are never settings and never in settings export.

### 5.7 Privacy documents and Play
- `PRIVACY.md`, `PRIVACY.cs.md`, `PRIVACY.sk.md`: new row in the section 3 table ("You create or join a group outing: friends' phones you invited, directly over Bluetooth/Wi-Fi (Google Play services Nearby) or your local network: your position, dose rate, finds you chose to share, end-to-end encrypted, never via the developer"); new bullet in permissions (Nearby devices: connect to friends' phones); keep section 2 "no accounts, no server". Do not touch the gist.
- Data safety (docs/RELEASING.md), checked against Google Play Console Help "Provide information for Google Play's Data safety section" (support.google.com/googleplay/android-developer/answer/10787469): data is not "collected" if it is "end-to-end encrypted such that it is unreadable by you or anyone other than the sender and recipient" (the help text requires that no intermediary and not the developer can read it), and a transfer "based on a specific user-initiated action" the user reasonably expects is not "sharing". Group payloads (position, dose, finds) go only to members' phones over Nearby/LAN, encrypted with keys only members hold; relays are other members. So the form stays "No data collected" and "No data shared" (D10). Caveats to keep honest in PRIVACY: Google Play services' own Nearby processing is Google's; the join must be an explicit user action and the Group screen is the prominent disclosure. Re-read the exact form wording at submission. Google Play services' own Nearby telemetry is Google's. Re-check at release: the form wording "transferred... end-to-end encrypted" exemption.
- Play permissions: no sensitive-permission declaration (no background location). FGS declaration text update (3.6). Nearby is not allowed on devices without Play services: the feature simply shows "Nearby not available, use the local network".
- README: a "Group mode" feature bullet (hand-written area) and one hero image caption for store-assets ("Share live positions and finds with friends. No server, no signal needed.").

### 5.8 Store assets and screenshots
`tools/store-assets` needs one more scene "group": the map with three members, built from the deterministic `SimNetwork` fixtures (a scripted outing with synthetic names, no real data), rendered through Roborazzi like the other README shots, not hand-made.

## 6. Module plan and contracts

### 6.1 Modules
| Module | Type | Depends on | Content | Owner |
|---|---|---|---|---|
| `:core:group` | pure Kotlin/JVM | `:core:model`, coroutines | model, wire codec, envelope, crypto interface + JDK test impl, roster fold, version vectors, `GroupSyncEngine`, `LinkSession`, presence, retention, `SweepSplit`, simulation (`:core:group` testFixtures) | group-core |
| `:core:spake2` | pure Kotlin/JVM | none | `Spake2` extracted from `:core:adb` (D1) | group-core |
| `:core:group-transport-nearby` | Android lib | `:core:group`, `play-services-nearby` | `NearbyConnectionsTransport`, permission preflight helper | group-transport |
| `:core:group-transport-lan` | Android lib | `:core:group` | `LanTransport` (NSD + TCP), manual connect | group-transport |
| `:core:data` (additions) | Android | `:core:group` | Room entities/DAOs v13, `RoomGroupStore`, key store on `SecretCipher`, `AndroidGroupCrypto` (Keystore) | group-core (data part) |
| `:feature:group` | Android/Compose | `:core:group`, `:core:designsystem` | create/join/members/leave/outing screens, QR payload use, settings | group-ui |
| `:feature:map` (additions) | | `:core:group` (model only) | `GroupMapPlugin`, `GroupMapState` | group-ui + map owner |
| `:app` | | all | `GroupHost` attached to `RadiacodeService`, DI in `AppGraph`, permission rationale, notifications, routes, manifest, Records integration | integrator |
Order of work: group-core first (interfaces below frozen in the first PR), transports and UI in parallel against the interfaces and the simulator.

### 6.2 Core types (`:core:group`, package `app.fieldtick.group`)
```kotlin
@JvmInline value class MemberId(val hex: String)          // 32 hex chars
@JvmInline value class GroupId(val hex: String)
@JvmInline value class OutingId(val hex: String)
data class StreamId(val scope: String, val member: MemberId) // scope = GroupId.hex or OutingId.hex

enum class Role { ORGANIZER, MEMBER }
enum class MemberState { ACTIVE, LEFT, REVOKED }

data class Member(
    val id: MemberId, val signPub: ByteArray, val agreePub: ByteArray,
    val name: String, val colourArgb: Int, val role: Role, val state: MemberState,
    val clockOffsetMs: Long = 0, val lastHeardMs: Long? = null,
)
data class Group(
    val id: GroupId, val name: String, val me: MemberId, val organizer: MemberId,
    val controlGen: Int, val createdAtMs: Long, val dissolved: Boolean = false,
)
enum class OutingState { ACTIVE, ENDED }
data class Outing(
    val id: OutingId, val group: GroupId, val name: String, val startMs: Long, val endMs: Long?,
    val startedBy: MemberId, val gen: Int, val state: OutingState,
    val mySessionUuid: String? = null,
)

/** A signed, encrypted, relayable record. `bytes` is the exact wire form (what is stored and forwarded). */
class Envelope(
    val group: GroupId, val scope: String, val gen: Int, val writer: MemberId,
    val seq: Long, val type: Int, val hlcMs: Long, val bytes: ByteArray,
)

/** Decoded, verified event. */
sealed interface GroupEvent {
    val writer: MemberId; val seq: Long; val hlcMs: Long
    data class Fix(override val writer: MemberId, override val seq: Long, override val hlcMs: Long,
        val tMs: Long, val latE7: Int, val lonE7: Int, val accDm: Int, val doseNSvH: Long?, val cps: Long?,
        val speedCmS: Int?, val headingDeg: Int?) : GroupEvent
    data class FindMade(/* uuid, tMs, lat/lon, name, note, peakDoseNSvH, peakCps, ratio, band, photoBlobs */) : GroupEvent
    data class FindEdited(/* uuid, changed fields */) : GroupEvent
    data class FindDeleted(/* uuid */) : GroupEvent
    data class AlarmRaised(/* level, tMs, lat/lon?, doseNSvH, kind */) : GroupEvent
    data class CoverageAdded(/* gridId, z, cells */) : GroupEvent
    data class SweepPlanned(/* planId, polygon, spacingM, bearingDeg */) : GroupEvent
    data class SweepClaimed(/* planId, line, claim */) : GroupEvent
    data class ProfileChanged(/* name, colour, caps */) : GroupEvent
    data class Endorsed(/* subject, keys, name, colour, role */) : GroupEvent
    data class Revoked(/* subject, cutoffs */) : GroupEvent
    data class OutingStarted(/* outingId, name, startMs */) : GroupEvent
    data class OutingLeft(/* reason */) : GroupEvent
    data class Unknown(override val writer: MemberId, override val seq: Long, override val hlcMs: Long, val type: Int) : GroupEvent
}

/** Seq ranges held per stream; normally one range. */
class VersionVector(/* Map<StreamId, RangeSet> */) {
    fun has(stream: StreamId, seq: Long): Boolean
    fun missingFrom(other: VersionVector): List<Pair<StreamId, LongRange>>   // what `this` has and `other` lacks
    fun add(stream: StreamId, seq: Long)
}
data class Presence(val member: MemberId, val pSeq: Long, val tMs: Long, val lat: Double, val lon: Double,
    val accM: Float, val speedMps: Float?, val headingDeg: Float?, val doseMicroSvH: Double?, val batteryPct: Int?, val lastHeardMs: Long)
```

### 6.3 Transport (implemented by transport agents, consumed by `LinkManager`)
```kotlin
interface GroupTransport {
    val id: TransportId                        // NEARBY, LAN, SIM
    val capabilities: TransportCaps            // maxFrameBytes, lowPowerCapable, bandwidthClass
    val events: Flow<TransportEvent>           // PeerFound / LinkUp / LinkDown / Frame(linkId, bytes)
    /** Begin advertising and discovering for [hint]s (rotating tags, section 3.2). Idempotent. */
    suspend fun start(local: LocalAdvert, hints: Set<GroupHint>, mode: DutyMode)
    suspend fun setDutyMode(mode: DutyMode)    // IDLE, LOW_POWER_ADVERTISE, DISCOVER_BURST, DISCOVER_DUTY, FULL
    suspend fun connect(peer: PeerRef)
    /** Suspends under back-pressure; returns false when the link is gone. Never throws for peer failures. */
    suspend fun send(link: LinkId, frame: ByteArray): Boolean
    suspend fun close(link: LinkId)
    suspend fun stop()
    suspend fun requestHighBandwidth(link: LinkId)   // no-op where unsupported
}
data class LocalAdvert(val hint: GroupHint, val memberHint: ByteArray, val lanPort: Int? = null)
sealed interface TransportEvent {
    data class PeerFound(val peer: PeerRef, val hint: GroupHint, val memberHint: ByteArray) : TransportEvent
    data class LinkUp(val link: LinkId, val peer: PeerRef, val incoming: Boolean, val authDigits: String?) : TransportEvent
    data class Frame(val link: LinkId, val bytes: ByteArray) : TransportEvent
    data class LinkDown(val link: LinkId, val reason: String) : TransportEvent
}
```
Rules: frames are delivered at most once per receipt, may be reordered across a link's lifetime and lost on link death; a transport never parses frames, never retries on its own beyond reconnecting; `send` must not block the caller more than 5 s.

### 6.4 Core services
```kotlin
interface GroupCrypto {                       // JDK impl in testFixtures, Keystore impl in :core:data
    fun identity(): Identity                  // signPub, agreePub, memberId
    fun sign(data: ByteArray): ByteArray
    fun verify(pub: ByteArray, data: ByteArray, sig: ByteArray): Boolean
    fun agree(peerAgreePub: ByteArray): ByteArray          // ECDH with the identity key
    fun ephemeral(): EphemeralKey                           // pub + agree(peerPub)
    fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, len: Int): ByteArray
    fun seal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plain: ByteArray): ByteArray
    fun open(key: ByteArray, nonce: ByteArray, aad: ByteArray, cipher: ByteArray): ByteArray?   // null = auth failure
    fun random(n: Int): ByteArray
}

interface GroupStore {                         // Room impl in :core:data, InMemoryGroupStore in testFixtures
    suspend fun groups(): List<Group>
    suspend fun saveGroup(g: Group)
    suspend fun members(g: GroupId): List<Member>
    suspend fun upsertMember(g: GroupId, m: Member)
    suspend fun outings(g: GroupId): List<Outing>
    suspend fun saveOuting(o: Outing)
    /** Idempotent. Returns Inserted, Duplicate (same bytes) or Conflict (same (stream,seq), different bytes). */
    suspend fun putEnvelope(e: Envelope): PutResult
    suspend fun nextSeq(stream: StreamId): Long                // persisted before use (write-ahead)
    suspend fun versionVector(g: GroupId): VersionVector
    suspend fun envelopes(stream: StreamId, from: Long, to: Long, limit: Int): List<Envelope>
    suspend fun markCompacted(stream: StreamId, below: Long)
    suspend fun saveKey(g: GroupId, scope: String, gen: Int, key: ByteArray)
    suspend fun loadKey(g: GroupId, scope: String, gen: Int): ByteArray?
    suspend fun deleteGroup(g: GroupId)
    fun observeTrack(o: OutingId, m: MemberId): Flow<List<TrackPoint>>
    fun observeFinds(o: OutingId): Flow<List<GroupFind>>
}

/** The facade the UI and app use. */
interface GroupRepository {
    val groups: StateFlow<List<GroupSummary>>
    fun outing(id: OutingId): Flow<OutingSnapshot>            // members, presence, tracks, finds, sync status
    val presence: StateFlow<Map<MemberId, Presence>>          // active outing, all members incl. me
    val syncStatus: StateFlow<SyncStatus>                      // links, per member "complete/incomplete", queued, last sync
    suspend fun createGroup(name: String): Group
    fun beginInvite(group: GroupId): InviteSession             // exposes payload string + state flow (waiting/request/approved/expired)
    suspend fun joinFromQr(payload: String): JoinSession       // flow of JoinState with the request approval on the inviter side
    suspend fun startOuting(group: GroupId, name: String): Outing
    suspend fun joinOuting(id: OutingId, mySessionUuid: String?)
    suspend fun leaveOuting(id: OutingId)
    suspend fun setSharing(sharing: SharingState)               // ON, GHOST
    suspend fun removeMember(group: GroupId, member: MemberId)  // organizer only
    suspend fun leaveGroup(group: GroupId)
    suspend fun dissolve(group: GroupId)
    suspend fun keepFind(id: GroupFindId): Long                 // copies into the user's finds with origin
}

/** Called by the app side. Everything the survey produces flows in through here. */
interface GroupFeed {
    fun onFix(fix: GeoFix, doseMicroSvH: Double?, cps: Double?)          // engine -> adaptive Fix + Presence
    fun onFind(find: FindSnapshot)
    fun onFindEdited(find: FindSnapshot); fun onFindDeleted(uuid: String)
    fun onAlarm(level: AlarmLevel, text: String, doseMicroSvH: Double?, at: GeoFix?)
    fun onCoverage(gridId: String, cells: LongArray)                     // from the coverage helper
}
interface GroupHost {                         // attached to RadiacodeService
    fun attach(scope: CoroutineScope, transports: List<GroupTransport>, clock: GroupClock)
    suspend fun detach()
    val needsLocation: Boolean                // true while an outing is active and sharing
}
```
`GroupSyncEngine` (internal to core) owns: link sessions, summaries, outbox, relay, parking, validation, rekey, retention; public surface is only `GroupRepository` + `GroupFeed` + `GroupHost`.

### 6.5 Coverage/sweep contract (consumed by coverage-nav)
```kotlin
interface CoverageSink { fun publish(gridId: String, cells: LongArray) }            // implemented by group-core's GroupFeed
interface CoverageSource { fun remoteCells(): Flow<RemoteCells> }                    // RemoteCells(memberId, gridId, cells: LongArray)
object SweepSplit {                                                                   // pure, deterministic, unit-tested
    fun assign(lineCount: Int, members: List<MemberId>, claims: Map<Int, MemberId> = emptyMap(),
               weights: Map<MemberId, Double> = emptyMap()): Map<MemberId, List<Int>>
}
sealed interface NavTarget { data class Member(val id: MemberId) : NavTarget; data class GroupFindTarget(val id: GroupFindId) : NavTarget }
```
Cell encoding: `Long` = `(z.toLong() shl 56) or (x.toLong() shl 28) or y` for web-Mercator tiles up to z=24 (coverage-nav may use another gridId; group-core treats cells as opaque longs per gridId).

## 7. Room schema v13 (next after v12; now v20, see 14.7)
Revised after review: `core/data/schemas/.../9.json` already exists (`voice_notes`), so group first planned v10; at implementation time v10-v12 were taken too, so group is **v13**; coverage-nav and check-source must chain from the highest existing version (check `ls core/data/schemas` immediately before adding; the later one renumbers). AutoMigration(12, 13) (additive: new tables + one nullable column). Test `migrate12To13AddsGroupTablesAndSessionLink`. Extra table `group_equivocations(scope, memberId, seq, hash BLOB, bytes BLOB)` keeps the second conflicting envelope as evidence (the `group_events` PK cannot hold both). `group_events.bytes` is nullable: a compacted row keeps its key, hash and `compacted=1` but not its payload, so `have` stays derivable from rows.

| Table | Columns | PK / indices |
|---|---|---|
| `group_groups` | groupId TEXT, name, meId TEXT, organizerId TEXT, controlGen INT, createdAtMs, dissolved INT, lastActiveMs | PK groupId |
| `group_members` | groupId, memberId, signPub BLOB, agreePub BLOB, name, colourArgb INT, role INT, state INT, joinedAtMs, revokedCutoffJson TEXT?, clockOffsetMs INT, lastHeardMs INT? | PK (groupId, memberId) |
| `group_outings` | outingId TEXT PK, groupId, name, startMs, endMs?, startedBy, gen INT, state INT, mySessionUuid? | idx (groupId, startMs) |
| `group_events` | groupId, scope, memberId, seq INT, gen INT, type INT, hlcMs INT, bytes BLOB (the envelope), hash BLOB(8), compacted INT | PK (scope, memberId, seq); idx (groupId, type, hlcMs) |
| `group_track_points` | outingId, memberId, seq, tMs, latE7, lonE7, accDm, doseNSvH?, cps? | PK (outingId, memberId, seq); idx (outingId, memberId, tMs) |
| `group_finds` | findUuid TEXT PK, outingId, memberId, tMs, latE7?, lonE7?, name, note, peakDoseNSvH, peakCps, ratio?, band INT, photoBlobsJson, deleted INT, savedFindId INT? | idx (outingId) |
| `group_coverage` | outingId, gridId, cell INT64, memberId, firstMs | PK (outingId, gridId, cell) |
| `group_sweep` | outingId, planId, planJson, claimsJson, hlcMs, writer | PK (outingId, planId) |
| `group_blobs` | blobId TEXT PK, groupId, outingId, size, sha256 BLOB, state INT, path TEXT? | |
| `sessions` | + `groupOutingId TEXT NULL` | idx |
`have` ranges are derived from `group_events` (SELECT seq ordered, group into ranges) and cached in memory; no separate table. `group_events` holds the relay copy; projections (`track_points`, `finds`, `coverage`, `sweep`, `members`) are rebuildable from it (an `algo` version like `heat_state` triggers a rebuild). Cascade: deleting a group deletes its rows in one transaction (no FKs between group tables and `sessions`, to keep v8 `finds`/`sessions` migration trivial). Plain lat/lon in Room like `samples` (same threat model as the rest of the DB: private storage, no backup).

## 8. Test fixtures and simulation (`:core:group` testFixtures)
```kotlin
class SimNetwork(seed: Long, val clock: VirtualClock) {
    fun node(name: String, crypto: GroupCrypto = JdkGroupCrypto(seed)): SimNode
    fun link(a: SimNode, b: SimNode, profile: LinkProfile = LinkProfile.GOOD)
    fun cut(a: SimNode, b: SimNode); fun heal(a: SimNode, b: SimNode); fun partition(vararg groups: Set<SimNode>)
    fun advance(ms: Long)                          // deterministic virtual time, runs delivery queue
    fun settle(maxMs: Long = 600_000): Boolean     // advance until no traffic besides heartbeats
}
data class LinkProfile(val latencyMs: LongRange, val lossPct: Double, val dupPct: Double, val reorderPct: Double,
    val bytesPerSec: Int, val maxFrame: Int = 32_000)
class SimNode(val repo: GroupRepository, val store: InMemoryGroupStore, val feed: GroupFeed) {
    fun walk(path: List<GeoFix>, everyMs: Long); fun markFind(name: String); fun crash(); fun restart()
}
```
All transports and the clock are injected; the engine takes `GroupClock` and a `CoroutineScope` on a `TestDispatcher`, so a 4-node 8-hour outing simulates in under 2 s. `JdkGroupCrypto` uses JDK EC/AES.

## 9. Test and verification plan

### 9.1 Unit tests (JVM, `:core:group`)
- Wire codec round-trips and golden vectors (varint, envelope, every event type), malformed/truncated/oversized rejection, unknown version/type relay.
- Crypto: seal/open, tamper each field (header, ct, seq, scope, writer) fails, nonce uniqueness test, DER<->raw signature, HKDF RFC 5869 vectors.
- Join handshake: honest run; wrong invite secret; expired/used invite; MITM substituting keys (pin fails); replayed JoinRequest; rate limit.
- Roster fold: endorsement chains, revocation wins, out-of-order arrival converges, cutoffs, organizer transfer.
- `VersionVector`/range sets: add, merge, missingFrom, large gaps, property tests.
- `SweepSplit`: deterministic, exact partition, claims override, weights, empty/one member.
- Retention and compaction: caps, `TrackSummary` then drop, `CompactedMarker`.

### 9.2 Property-based simulation tests (seeded generator in test code; no new dependency)
For 200+ seeds each (CI runs 50; nightly 2 000): random topology of 2-6 nodes, random schedule of {walk, find, edit, delete, alarm, coverage, cut, heal, crash/restart, join mid-outing, leave, revoke, duplicate/reorder/loss bursts}; then heal all, `settle()`, and assert:
1. **Convergence:** every node's projections (tracks, finds, coverage, plan, roster) are identical for every outing/scope it holds keys for.
2. **No loss:** every event ever committed by a live-or-restarted writer is present on every key-holding node.
3. **Idempotence:** replaying any frame any number of times changes nothing.
4. **Safety:** no node holds events of a scope it has no key for; a revoked member's events beyond the cutoff are on no node; equivocation is flagged, never applied twice.
5. **Liveness bound:** after healing, convergence within `O(events / bandwidth + diameter x summaryInterval)` virtual time.
6. **Late joiner** matches a node that was present all along (for its scope).
7. **Crash safety:** killing a node at any step then `restart()` never reuses a seq and never loses committed events.
Named scenarios (deterministic): A-B-C chain with B walking away; two partitions each recording 2 h then merging; phone off for 3 h; joiner mid-outing; removal during a partition; clock skew +-10 min.

### 9.3 Transport tests
- `LanTransport` JVM tests against loopback sockets (no Android) for framing and reconnect; NSD wrapper tested on Android only.
- **Two emulators** (two emulators other than any one reserved for other work). Revised after review: each emulator sits behind its own NAT and reaches the host as `10.0.2.2`, so for each direction: `adb -s B forward tcp:7001 tcp:<fixedDebugPortB>` and A dials `10.0.2.2:7001` (one direction is enough since the link is bidirectional; forward the other way too to test both dialing orders). NSD does not work across emulators, so discovery is manual; the QR payload is pasted as text; use the manual `host:port` connect in the LAN transport debug screen (Settings > Developer options), run with the fixed debug port, run the whole flow: create group, QR payload copied as text (debug "paste invite"), join, outing, fixes via `emu geo fix` on each emulator, finds, kill one emulator's app, wait, restart, verify catch-up. (Emulators are only used by an agent that the coordinator assigns; the user's real phone is never touched.)
- Nearby needs **real phones** (emulators have no Bluetooth): checklist in 9.5.

### 9.4 UI tests
Compose tests with `FakeGroupRepository` for screens (create, invite QR, join states, members list, leave/remove confirmations, rekey banner, empty/error states); Roborazzi shots for the group map scene, members strip, join screens (en/cs/sk, dark, large font); `I18nResourcesTest`; `checkDocs` for settings and permissions.

### 9.5 Real-phone matrix (cannot be automated)
Two or three phones (at least one Pixel-class on stock Android 14+ and, if possible, one without Play services or GrapheneOS), outdoors: join by QR; range test (open air, forest); walk out of range and back, verify catch-up within 60 s of reconnection; airplane mode on/off; battery log over 2 h; third phone as relay (A-B-C chain by distance); permission denial paths; revoke and rekey; app killed by the OS and restarted.

### 9.5a Crypto review agent (decision D6)
Before release a dedicated crypto-review agent (not the implementers) reviews the implemented code of 2.2-2.5 and 4.2: nonce uniqueness incl. crash/restore, subkey separation, signature domain separation, join handshake and SPAKE2 use, KeyUpdate/KeyGrant validity, Keystore key use, error paths that leak. Its findings are fixed or documented before the release; no external audit.

### 9.6 Acceptance criteria
1. A member joins by scanning a QR and sees the others within 10 s, in range.
2. Positions of members are on the map within 10 s moving (30 s stationary); staleness is visible.
3. A find made by one member is on the others' maps within 5 s when linked; after any disconnection up to 8 h it appears within 60 s of the first link back (any member in the chain).
4. After a 3-hour split and reunion, all members' tracks and finds are identical on all phones (property tests prove it; real-phone test confirms).
5. Killing and restarting the app loses no committed event and reuses no seq; the outing resumes.
6. All traffic is ciphertext (test inspects frames from the simulator and a loopback capture on LAN: no plaintext coordinates, names or finds).
7. A revoked member cannot decrypt anything written after rekey, and their later events are rejected.
8. No group tables or keys in a backup; no memberId or key in an exported trip file.
9. Battery targets of 3.6 measured and recorded (not necessarily met).
10. Nothing is sent when no outing is active or when Ghost is on; "Share my location" state is always visible in the notification and the Group screen.
11. All strings in en/cs/sk, TalkBack labels for members chips and markers, M3 components, works at 200 % font and in dark mode.
12. `generateDocs checkDocs`, `:core:group:test`, transports' tests, `:feature:group` tests, `:app:compileDebugKotlin` (default and `-Pfieldtick.playBuild=true`) pass.

## 10. UX outline (for group-ui)
Entry points: Settings > Group; Live screen strip "Start a group" (when none); Map layers sheet "Group". Screens: (1) Group home (list of groups, "Create", "Join by scanning"); (2) Group detail (members with role, colour, state, last seen; "Invite" shows the QR large with the 10-min countdown and "Waiting for <n>"; organizer "Remove", member "Leave"; sharing toggle with ghost explanation); (3) Join (camera scan, name+colour, "Waiting for <inviter> to accept", result); (4) Outing sheet (start/join/leave, sync status "synced with 3 of 4, Alex last 12 min ago", transports status, battery hint); (5) rekey/revoke confirmations written in plain words ("Alex will not see anything new. What Alex already received stays on their phone."). Components: M3 Expressive (`ButtonGroup`, `LoadingIndicator`, `FloatingToolbar` where the app already uses them), no custom chrome. Consent copy on first create/join: what is shared (position, dose, finds you share), with whom (only the members, encrypted), when (only during an outing), how to stop (Ghost / Leave).

## 11. Delivery sequence
1. group-core PR1: types, wire, crypto interface + JDK impl, store interface, in-memory store, `SimNetwork` skeleton, codec + roster + vector tests. Interfaces frozen here.
2. group-core PR2: engine (links, anti-entropy, relay, parking), property tests green.
3. In parallel: transports (LAN first: also unblocks emulator testing), Room v13 + `RoomGroupStore` + Keystore crypto, `:feature:group` against `FakeGroupRepository`.
4. Integration: `GroupHost` in `RadiacodeService`, `GroupFeed` wiring in `SurveyEngine`/finds/alarms (one small hook each), map plugin, Records tab, share/export, settings, strings, permissions + docs, README/PRIVACY/Play text, store-assets scene.
5. Coverage/sweep hooks when coverage-nav lands (contract 6.5), then real-phone matrix.

## 12. Risks and decisions
Risks
| # | Risk | Mitigation |
|---|---|---|
| R1 | **Nearby Connections needs Google Play services.** The owner's phone runs GrapheneOS (sandboxed Play services; Nearby support is not guaranteed) and sideload/F-Droid users may have none. The feature's headline (no signal needed) then relies on LAN/hotspot. | Transport abstraction; LAN is a first-class transport; D3 builds a Play-free Wi-Fi Aware transport (AOSP API, needs `NEARBY_WIFI_DEVICES`) in phase 2. Review note: the owner's own phone runs GrapheneOS, where Nearby Connections via sandboxed Play services is unverified (no public confirmation found); test it on that phone first and treat LAN + hotspot as the first-class transport until then; capability probing with a clear "Nearby not available" message; the feature must be tested on the owner's phone early. |
| R2 | Nearby range/reliability in forest and with 4+ phones | Mesh/store-and-forward; honest UI copy; field test matrix; link cap of 4 |
| R3 | Battery | Duty cycling, low-power BLE, measurements before release |
| R4 | Play review: Nearby permissions and FGS text | Minimal permission set, `neverForLocation`, FGS declaration update, video of join and outing |
| R5 | Crypto built from JCA primitives (no Noise/Signal library) | Small, standard, reviewed construction, test vectors, one external review recommended before release (D6) |
| R6 | Per-event ECDSA cost on old phones | Budget tests; hash-chain with periodic signatures as optimisation (D5) |
| R7 | Keystore variance (some OEM TEEs lack AGREE_KEY or are slow) | software-key fallback behind `GroupCrypto`; capability test at first use |
| R8 | A member's phone clock wildly wrong | Section 4.8; correctness never depends on wall clocks |
| R9 | Retracting a shared find cannot delete a friend's saved copy | Stated in UI; `FindDelete` removes only the display copy |
| R10 | Room version collides with other agents' schema work | v9 is voice_notes; group ended up at v13; later agents chain v14+ (checked just before) |

Decisions (made by the owner)
| # | Question | Decision |
|---|---|---|
| D1 | Short typed code for joining? | **Yes, phase 1**, as a SPAKE2 password using our own `Spake2.kt` (extracted to `:core:spake2`, see 2.3); QR stays the recommended path. |
| D2 | Removal authority | Organizer only removes; anyone can leave. |
| D3 | Play-free Wi-Fi Aware transport | Phase 2; keep `GroupTransport` ready (Aware publish/subscribe messages are a good fit for Presence). |
| D4 | Earlier outings readable by new members | No (superseded by group-orgs 16.5: the approver chooses a history window, default "from now on"). |
| D5 | Signatures | Per-event ECDSA. |
| D6 | Crypto review | No external audit; a dedicated crypto-review agent reviews the implementation before release (9.5a). |
| D7 | Auto-share defaults | Finds are shared automatically during an outing except finds marked private; member-alarm notifications are opt-in (`group.notifyMemberAlarms` default off). A new find's first send is held back briefly (15.2, "First send of a new find"), so a Private choice in quick capture means it never leaves the phone. |
| D8 | Members without a detector | Allowed (map, positions, finds only). |
| D9 | Maximum group size | 8 members. |
| D10 | Data safety wording | Stays "No data collected": payloads to other members are end-to-end encrypted. Wording confirmed in 5.7. |

## 13. Implementation notes: transports (group-transport)

Modules `:core:group-transport-nearby` (`app.fieldtick.group.transport.nearby`) and `:core:group-transport-lan` (`app.fieldtick.group.transport.lan`), both Android libraries on `:core:group`; `:app` depends on both. The LAN TCP core uses `java.net` only, with NSD behind `LanDiscovery`, so its integration tests run on the plain JVM. Wi-Fi Aware (D3) is phase 2 and is not in the tree: `TransportId` has no AWARE value yet, so the stub is only this paragraph; adding one means a new `TransportId` and a transport implementing the same `GroupTransport`.

### 13.1 Contract additions (backwards compatible with 6.3)
- `GroupTransport.status: StateFlow<TransportStatus>` (default `Ready`), file `core/group/.../TransportStatus.kt`. `TransportStatus` is `Stopped | Ready | PermissionsMissing(list) | Unavailable(reason, detail)`; reasons: `PLAY_SERVICES_MISSING`, `NEARBY_API_UNAVAILABLE`, `BLUETOOTH_OFF`, `LOCATION_OFF`, `WIFI_OFF`, `NO_NETWORK`, `CLIENT_ISOLATION_SUSPECTED`, `NOT_IMPLEMENTED`, `FAILED`. `start()` never throws for availability problems; it publishes the status and returns. The UI shows an actionable message and, for `PLAY_SERVICES_MISSING` / `NEARBY_API_UNAVAILABLE`, offers "use the local network". After the user grants permissions the host calls `start()` again (idempotent).
- Ids: `PeerRef.id` is the Nearby endpoint id, or `host:port` (`[v6]:port`) for LAN; `LinkId` values are `nb:<endpointId>:<n>` and `lan:<n>:<rand>`, unique per transport instance (core must still namespace them per transport, e.g. by `PeerRef.transport`).
- `LocalAdvert.hint` is the advertised tag and `start(hints = ...)` is the accepted set: the core must call `start` again at every 6 h bucket rollover (and pass buckets -1, 0, +1 as `hints`). A transport restarts advertising only when the tag changed.
- Dedupe by member id after auth is the LinkManager's job (3.4): transports never see member ids, only the rotating `memberHint`. Hence there is **no multiplexer** class; `GroupHost.attach(transports: List<GroupTransport>)` already is one.
- **Dial hint (round-1 fix, was critical).** `connect(peer)` presents in the LAN hello / Nearby endpoint info the hint the peer was *discovered* with (it advertises it, so it accepts it), not this phone's own advert; the own advert only for a peer never discovered (manual `host:port`; after its first hello the transport remembers the hint that peer presented). A phone advertises one hint but needs links for several purposes: with its own hint a member that missed a rekey was refused by everyone on the new key for good (and never got the `KeyUpdate`), a second group never linked, and an inviter could not link its own group while an invite was open. The answering side still sends its own advert (which the dialer discovered it with). Tests: `LanPeerHintTest`, `NearbyTransportTest.aConnectionRequestCarriesTheHintThePeerWasDiscoveredWith`; `SimNetwork.dialerPresentsPeerHint` models it (`-Dgroup.sim.ownHintDial=1` reproduces the old behaviour: the 18 stranded seeds of the round-1 report and `E2eFindingsTest.membersRelinkWhileAnInvitationIsOpen` fail). This also removes the "single-hint gate" limitation of the e2e report: during an invite or a join the phone advertises the join hint, other members cannot discover it, but it discovers them (FULL duty) and dials them with their own hint.
- **Link rotation at the cap (round-1 fix).** With the simulator's link caps on (Nearby 4, LAN 12), five phones that link to each other fill every Nearby slot and a sixth (late joiner, member back in range, joiner at an open invite) was refused for good. `LinkManager.rotateOut` now closes this phone's oldest link, at most once per 2 min, when every slot is taken and (a) a member is discovered that nothing has been heard from (directly or relayed) for 3 min, or (b) an invite is open or a join runs; the rotated peer is not relinked for 60 s (its hello is refused). In a full mesh the rotated peer stays reachable through the others.
- Re-announcement: after a failed or dropped connection the transport re-emits `PeerFound` for a still-known endpoint once its backoff (2 s .. 60 s, jitter) has elapsed, and ignores `connect()` calls before that moment. The core simply calls `connect` on every `PeerFound` (smaller memberId dials; manual mode dials either way).

### 13.2 Nearby
- `Strategy.P2P_CLUSTER`, service id `app.fieldtick.group`, endpoint info (not name) = `EndpointInfo`: `[v=1][8B hint][4B memberHint]`, 13 bytes, binary; foreign or malformed infos are ignored. Incoming connections are accepted only if the info's hint is in `hints` (strangers are rejected); `authDigits` are passed through in `LinkUp` for the join flow. Link cap 4 (`NearbyConfig.maxLinks`), BYTES payloads only (other payload types are dropped), frames up to 32 000 B.
- Duty (3.6): advertising stays on in every mode except `IDLE` (low-power/BLE except `FULL`); discovery is `FULL` continuous, `DISCOVER_BURST` 8 s on / 7 s off, `DISCOVER_DUTY` 8 s on / 22 s off. Gap for group-core: the table's third cycle (alone > 10 min, 8 s on / 52 s off) has no `DutyMode`; add `DISCOVER_SLOW` or accept that `DISCOVER_DUTY` covers it.
- **FULL-mode rediscovery (group-final-fix, G-1).** Play services keeps an endpoint it found with its old info: a joiner that re-advertised under its cached endpoint id with a join hint was seen by an inviter that was already discovering only at Play services' own discovery switch, over 5 minutes later. `FULL` therefore restarts discovery after `NearbyConfig.fullRediscoverMs` (30 s), backing off by half each time up to `fullRediscoverMaxMs` (2 min); a repeated `start` in `FULL` keeps the cycle. A `start` with new accepted hints while `FULL` discovery runs restarts it at once, because an endpoint found before its hint was accepted was dropped and is not reported again.
- `requestHighBandwidth` is a no-op: `ConnectionsClient` 19.5.1 has no public bandwidth-upgrade request (only the `onBandwidthChanged` callback), so the medium upgrade is automatic.
- Availability: `GoogleApiAvailability` (Play services missing, disabled, outdated) is checked before every start; Nearby calls run under a 20 s timeout and `ApiException` codes map to `TransportStatus` (API_NOT_CONNECTED/timeout means "Play services present but no Nearby", the sandboxed GrapheneOS case; unverified on a real device, treat LAN as primary there).
- Permissions: `NearbyPermissions.required(sdk)`: 31-32 BLUETOOTH_ADVERTISE/CONNECT/SCAN + fine/coarse location; 33+ the three + NEARBY_WIFI_DEVICES. `play-services-nearby` 19.5.1 carries the "Android Software Development Kit License" like `play-services-wearable` (already allowlisted by URL; `licenseeAndroidRelease` passes in all four configs). Its exported exposure-notification `WakeUpService` is removed from the merged manifest (`tools:node="remove"`, unused).
- Wiring: `GmsNearbyBackend(context)` + `GmsPlayServicesCheck(context)`; the permission check is `() -> NearbyPermissions.missing(Build.VERSION.SDK_INT) { ContextCompat.checkSelfPermission(...) == GRANTED }`.

### 13.3 LAN
- Production wiring: `LanTransports.create(context, LanConfig(fixedPort = if (debug) LanConfig.DEBUG_PORT else 0))` (NSD + beacon/probe discovery sharing one `LanDiagnostics` log; no TLS, the link layer authenticates and AES-GCMs every frame, see 3.3).
- Interfaces (hotspot fix, round 3): discovery uses every interface `LanInterfaces.eligible` accepts: up, not loopback, multicast-capable, a private or link-local IPv4 address, and not cellular/VPN/tunnel by name (`rmnet`, `ccmni`, `seth`, `wwan`, `v4-`/`clat`, `tun`, `ppp`, `ipsec`, `wg`, `dummy`, ...: a beacon there would leave the local network). The interface list comes from `java.net.NetworkInterface`, not from `ConnectivityManager`: on the phone that **shares** a hotspot the access-point interface (`ap0`, `wlan1`, `swlan0`; 192.168.x.1 or 10.x.x.1) is a tethering downstream, not a `Network`. It used to send and listen on the first private interface only (possibly a VPN `tun` or the upstream Wi-Fi).
- Sockets per destination (`LanNetwork.socketFactoryFor(host)`): bound to the Wi-Fi/Ethernet `Network` whose subnet holds the host (a phone that **joined** a hotspot: that Wi-Fi often has no internet and mobile data stays the default network, so an unbound socket would leave over mobile data), unbound for a host on an eligible interface that is not a `Network` (this phone's own hotspot clients: the system's local-network routes reach them). Binding every dial to "the" Wi-Fi sent dials to hotspot clients out of the upstream Wi-Fi on a phone sharing a hotspot while on Wi-Fi.
- Local network permission (Android 17, targetSdk 37): without `ACCESS_LOCAL_NETWORK` every LAN socket operation is blocked (TCP dials time out, UDP fails with EPERM, NSD refuses), so a pair of Android 17 phones found nobody and showed no reason. `LanNetwork.missingPermissions()` makes the transport report `PermissionsMissing` and keep advertising and discovery off; it polls every 2 s and starts as soon as the permission is granted (no transport restart, which would end an open invitation). The group's just-in-time request ("Nearby devices") includes it on API 37+, and the group screens show "Allow" for the LAN transport too.
- Wire: `u32 big-endian length` + body; length 0 = keepalive (never delivered); max 34 000 B (advertised cap 32 000); first frame each way is `LanHello = "FTL1" || hint8 || memberHint4`; a peer whose hint is not in `hints` is closed. Keepalive every 15 s idle, read timeout 45 s (half-open detection), write stall 10 s, `send` bounded by 5 s (a peer that does not drain is closed), max 12 links.
- Discovery: NSD type `_fieldtick-grp._tcp`, instance `ft-<hint16hex>`, TXT `mh=<memberHint8hex>` (the memberHint carrier required by `PeerFound`); resolves are serialised and retried (single-flight bug before API 34). Of the resolved addresses a private IPv4 is dialled first; an IPv6 link-local one keeps its `%scope` (it used to be stripped, which made it undialable when mDNS listed it first). Fallback without mDNS (`MulticastBeaconDiscovery`), on every eligible interface:
  - UDP multicast beacon `239.255.70.71:47771`, `"FTB1"||hint8||memberHint4||port16`, every 4 s while advertising, plus the same beacon as an IPv4 directed broadcast (x.y.z.255) on each interface (some hotspots pass broadcast and drop multicast); the multicast group is joined on every eligible interface and re-joined when the set changes.
  - Unicast probe `"FTP1"||hint8||memberHint4||port16||replyPort16` (20 B) while discovering: every round to the default gateway(s) of the Wi-Fi/Ethernet networks this phone is a client of (on a phone hotspot the gateway is the sharing phone), and at most once a minute to every host of each eligible /24-or-narrower subnet (never wider, never this phone's own address). A phone that is advertising answers a probe whose source lies on one of its own subnets with its `FTB1` beacon (18 B, never larger than the probe), unicast to `replyPort`, at most once a second per source, and also takes the probe itself as a sighting. So one exchange tells both phones about each other, in both roles (organizer on the hotspot host or on a client), even where multicast to hotspot clients is filtered.
  - Privacy: probe and answer carry exactly the fields the multicast beacon already broadcasts on the same network (rotating hint, member tag, TCP port); nothing goes to cellular or VPN interfaces, and answers go only to senders on this phone's own subnets. Accepted limit as before: anyone on the same Wi-Fi or hotspot sees that someone advertises a rotating tag.
  - The UDP socket on 47771 is open while advertising **or** discovering (a duty-cycled phone answers probes between its discovery windows); `CHANGE_WIFI_MULTICAST_STATE` (a `MulticastLock`) is held only while discovering.
- Network changes: `LanNetwork.changes` merges a `NetworkCallback` on a request with all capabilities cleared (the default request asks for INTERNET, which a hotspot without mobile data does not have; `onLinkPropertiesChanged` covers a client that roamed to a new address) with a 5 s poll of the eligible interface set, because switching this phone's own hotspot on or off produces no `NetworkCallback` at all. Each change re-advertises, restarts discovery and ends every redial back-off at once.
- Diagnostics: `LanTransport.diagnostics` keeps the last 200 lines (interfaces used and joined, beacons/probes heard, NSD errors, dial failures with the exception, links up/down, permission state), also logged under the logcat tag `FtGroupLan`. Hints appear as 4 hex digits at most, never names or positions. Group settings > Developer options > "Local network log" shows it with Copy.
- Client isolation: a heuristic. Three distinct discovered peers whose TCP connect times out (SYN dropped; a refusal does not count), with no link ever established, set `Unavailable(CLIENT_ISOLATION_SUSPECTED)`. Cleared on the first successful link.
- Reconnect: an outgoing link that drops for any reason other than `close()` is redialled with backoff 2 s .. 60 s; discovered peers for 15 min, manual peers until `stop()`.
- Manual connect (debug/emulator): `transport.connect(PeerRef(TransportId.LAN, "10.0.2.2:7001"))`, or without any UI: `LanConfig(fixedPort = LanConfig.DEBUG_PORT, debugPeersFile = File(filesDir, LanConfig.DEBUG_PEERS_FILE_NAME))` (debuggable builds only, integrator passes it) makes the transport dial every `host:port` line of that file (re-read every 3 s), so `adb -s <emu> shell run-as <pkg> sh -c 'echo 10.0.2.2:7001 > files/group-debug-peers.txt'` is the manual connect. A text field in Settings > Developer options is optional and is the integrator's.

### 13.4 Manifest and docs
Module manifests carry the permissions (merged only where the transport is linked): Nearby: BLUETOOTH_ADVERTISE, BLUETOOTH_CONNECT, BLUETOOTH_SCAN (neverForLocation), NEARBY_WIFI_DEVICES (neverForLocation), ACCESS_WIFI_STATE, CHANGE_WIFI_STATE; LAN: INTERNET, ACCESS_NETWORK_STATE, ACCESS_WIFI_STATE, CHANGE_WIFI_MULTICAST_STATE (and the app's ACCESS_LOCAL_NETWORK, requested with the group's Nearby devices ask on API 37+). Rationales are in `docs/permissions.rationale.json`. No new foreground-service type.

## 13. Implementation notes (group-core)
- Contract additions: `GroupStore` also has `saveSeed/seed` (roster roots), `putRejected`, `purgeAbove`, `recordEquivocation/equivocations`, `seqReserved/reserveSeqBlock`, `streams`, `envelopesByType`, `compactedBelow`, `keyGens/deleteKeys`, `loadHlc/saveHlc`, projection methods and `wipeAll`. `SeqSkip` ranges are NOT part of `have` (real events may exist elsewhere after a lost tail); they only silence the "incomplete" indicator.
- `LinkHello` carries `{v, memberId, nonce, optional endorsement}`; `LinkAuth` is the signature over `(group, nonceA, nonceB, idA, idB)`; the frame key derives from the static ECDH of both agree keys, so a member on an older key generation can still link and receive the `KeyUpdate`.
- The typed code is derived from the invite secret (`HKDF`, 40 bits) so both join paths advertise and discover with the same rotating join hint; the QR path never uses it as a secret. Typed-code SPAKE2 uses joiner confirmation first, so the inviter reveals nothing to a wrong guess; every started PAKE run that does not end in a valid confirmation counts as one of the 3 tries.
- `KeyUpdate`/`OutingStart` publish an 8-byte key check; a `KeyGrant` is adopted only when its key matches the organizer's published check.
- The joiner treats a QR as expired only 15 minutes after its stated expiry (phone clocks differ); the inviter enforces the real expiry.
- Phones outside an outing sync the control scope only while the Group screen asks for it (`setControlSyncWanted`), which is how "outing started" reaches them.

## 14. Round 2 contracts (group-core-2 <-> group-app-2)
Everything below is additive: new members of `GroupRepository` / `GroupFeed` / `GroupSettings` / data classes have defaults, so existing fakes and call sites compile unchanged. All items are implemented in `:core:group` by group-core-2 unless stated.

### 14.1 Protocol versions (unreleased builds before this round do not interoperate; versions are explicit)
- `EnvelopeCodec.VERSION = 2`: `Find` photo refs carry an optional full-size ref, `SweepPlan` uses the compact encoding (14.4), new events `SweepAccept` (type 23) and `SweepPlanPart` (type 24). An envelope with another version is dropped.
- `EnvelopeCodec.VERSION = 3` (group-c, section 15.1): `Find` and `FindEdit` carry the find's `publishable` flag. Builds write v3 and read `MIN_VERSION = 2 .. 3`; the version is passed from the signed header to `EventCodec.decode(…, version)`, which reads a v2 payload without the field (`Find` → not publishable, `FindEdit` → flag unchanged). Stored v2 logs (this phone's own from before the update, and older peers') therefore still load. A v2 build drops v3 envelopes like any unknown version, so a group needs every member on a v3 build to see each other's new events; unreleased builds only, as above.
- Round 2 (security): outing ids are bound to their starter (`OutingStart` row of 4.3). A build without this ignores nothing, but **this build ignores every outing an older build starts** (its random id does not match); outings already stored keep working. Unreleased builds only: every phone must run this build.
- Link HELLO v2: the body is `[u8 2][nonce12][AES-GCM(helloKey, plain)]`, `helloKey = HKDF(controlKey of the generation the tag belongs to, "ft.grp.hello.v2"||tag)`; plain = `memberId, nonce16, optional endorsement`. A passer-by who only knows the advertised hint learns nothing (no member id, no endorsement). An unknown HELLO version is logged as `protocol version` (not `bad frame`).
- Link frames v2: per-direction keys (`HKDF(linkKey, "ft.grp.link.i2r" | "ft.grp.link.r2i")`), nonce = `u32 0 || u64 counter` (counter sent before the ciphertext, covered by the AAD), receiver keeps a 256-wide sliding replay window (duplicates and reflected frames are dropped silently; reordering inside the window is fine).
- Presence replay high-water per member is persisted (`group_kv`), so replayed presence frames after a restart are ignored.

- `EnvelopeCodec.VERSION = 5` (group-decisions, 16.6): outing names and starts sealed under the outing key, `Endorse` with its writer's past. Builds read 2..5; HELLO v4, join protocol 3.
- `EnvelopeCodec.VERSION = 4` (group-orgs, section 16.6): several organizers and history sharing. Builds read 2..4 (their own stored logs); links between this build and older ones are refused at the HELLO (v3), the invite payload is v2 and the join request carries a join-protocol version, so an older build fails cleanly instead of half-syncing.

### 14.2 Blobs (photo thumbnails and full photos)
```kotlin
data class PhotoBlob(blobId: String, sha256: ByteArray, size: Int,                       // thumbnail (<= 640 px, <= 60 KB, EXIF stripped by the APP before addPhoto)
                     fullBlobId: String? = null, fullSha256: ByteArray? = null, fullSize: Int = 0)  // full photo, <= 8 MB, optional
// GroupRepository (defaults: addPhoto throws UnsupportedOperationException, flows emit UNKNOWN):
suspend fun addPhoto(outing: OutingId, thumbnail: ByteArray, full: ByteArray? = null): PhotoBlob   // store + content-hash ids; put the result into FindSnapshot.photoBlobs
fun blobState(blobId: String): Flow<BlobState>          // READY / DOWNLOADING(received,total) / QUEUED / WAITING_FOR_UNMETERED / UNAVAILABLE / EVICTED / QUOTA
suspend fun readBlob(blobId: String): ByteArray?         // plaintext bytes of a READY blob (also touches LRU)
suspend fun requestBlob(blobId: String, allowMetered: Boolean = false)   // "Get full photo": allowMetered = true when the user taps
suspend fun cancelBlob(blobId: String)
```
- Thumbnails are fetched eagerly for finds of the active outing, lowest priority (only when the link has nothing else queued), over every transport. Full photos only after `requestBlob`; without `allowMetered` they wait (`WAITING_FOR_UNMETERED`) until a LAN/hotspot link (`BandwidthClass.HIGH`) exists; with `allowMetered = true` they go over any link.
- Chunk = 24 000 B, resumable at any aligned offset, AES-GCM under `blobKey(outingKey)` with a random 96-bit nonce per chunk sent in front of the ciphertext (blobId = hex of `SHA-256(plaintext)[0..16)`; offsets are multiples of 24 000), verified against the `sha256` of the `Find`, content-hash dedupe. Caps: thumbnail 64 KB, full 8 MB, 20 MB per outing, per-group quota `GroupConfig.blobQuotaBytes` (default 200 MB) with LRU eviction of *received* blobs (own are never evicted; an evicted blob is `EVICTED` and refetched only on `requestBlob`).
- Relay: any member holding a blob serves it to any linked member of the same group; requests are answered only for blobs referenced by a known `Find` of the group.
- Files: `noBackupFilesDir/group-blobs/<groupHex>/<blobId>` (never in backups), metadata in `group_blobs`.

### 14.3 Power counters
`GroupRepository.powerStats: StateFlow<GroupPowerStats>` (updated every 2 s tick) and `fun resetPowerStats()`: per transport `TransportPowerStats(bytesTx, bytesRx, framesTx, framesRx, linksOpened, linkUpMs, wakeups (start() calls and duty transitions), modeMs)` plus engine totals `eventsIn`, `eventsOut`, `eventsPerSecond` (60 s EMA), `signs`, `verifies`, `aeadOps`, `blobBytesIn/Out`, `sinceMs`. In memory, reset on process start.

### 14.4 Sweep plans
- Wire: `SweepPlanWire` (`:core:group`) packs polygon and the `PlanParams` string as delta + zig-zag varint at ~0.5 m quantisation (`p=` polylines inside params are re-packed too, other keys are kept byte for byte) and deflates the result (inflate size cap). A plan that still exceeds one event (24 000 B) is split into `SweepPlanPart` events (`planId`, `index`, `count`, chunk); a plan is adopted only when every part is present. Total cap `SweepPlanWire.MAX_TOTAL_BYTES` (7 parts x 24 000 = 168 000 B deflated). The old wire cap of 512 B for `params` (`r.str(512)`) and the 4000 B `MAX_STR` are gone; the app may raise `PlanParams.MAX_BYTES` to `SweepPlanWire.MAX_PARAMS_CHARS` (250 000 chars before compression).
- `publishSweepPlan(plan)` throws `SweepPlanTooDetailedException(encodedBytes, maxBytes)` when the plan exceeds the cap (UI text: "This sweep plan is too detailed to share - increase the line spacing", en/cs/sk in the app). `SweepPlanWire.encodedSize(plan)` / `fits(plan)` allow checking before publishing.
- Consent: `GroupRepository.acceptSweepPlan(planId, accept)` writes `SweepAccept`. `SweepState` gains `accepted` (proposer always included) and `declined`; `SweepState.participants` = accepted members and **the split is computed over `participants` only** (`SweepSplit.assign(lineCount, state.participants.toList(), state.claims)`); members who declined or have not answered are excluded, identical on every phone. Claims and acceptances are kept per plan id: `GroupRepository.sweepPlans: StateFlow<Map<String, SweepState>>` has every plan of the active outing (the newest by hlc is `sweep`, as before). Claims by non-participants are ignored.
- Plan contest: a plan whose hlc is more than `GroupConfig.sweepMaxFutureMs` (30 min, default; phone clocks differ by up to 20 min in the simulator) ahead of the receiver's clock is not eligible until the receiver's clock catches up (re-evaluated every tick).

### 14.5 Roster, names, leaving
- Suspect members: an endorsement chain through a revoked member that reaches this phone's roster only after the revocation (a pre-written endorsement released later) gives no keys until the organizer confirms: `GroupRepository.suspectMembers(group)` / `confirmMember(group, member)` (UI: "added by a removed member": Remove / Confirm).
- Display names (member, group, outing) are sanitised at the model boundary (bidi/format/control characters removed, whitespace collapsed, truncated by code point, placeholder when empty).
- Leaving: `MemberLeft` is a normal log event. The leaver keeps the control key and a minimal link until a peer acknowledged it (or 10 min), then deletes the keys; peers not linked learn it from any peer that relayed it.
- `Welcome.outings` carries the keys of every active outing (`Welcome.outing` = first one).
- `GroupConfig.failFast` (tests on, production off): an exception while handling one transport event is logged to `GroupEngine.linkLog` and the event dropped; the collector keeps running.

- `GroupSummary.leaving` / `left` (round-1 fix): `leaving` while my leave or dissolve is still being handed on (keys kept), `left` once the group is no longer a working group here. The app no longer needs to infer this from key files.
- `SyncStatus.lastSyncMs` (round-1 fix, e2e #10) is the wall time of the last frame any live session received (summaries, batches, acks, heartbeats), kept after the link drops; `SyncStatus.members` also covers the group being synced outside an outing (Group screen open), not only the outing's group.

### 14.6 Late joiners and tracks
`TrackSummary` is projected into `OutingSnapshot.tracks` for streams whose fixes this phone never held: synthetic `TrackPoint.seq = (summarySeq - 2^40) * 4096 + pointIndex` (negative, sorts before real fixes). Real fixes arriving later for the summarised range remove that summary's synthetic points. `GroupEngine.outing()` loads each track once and then incrementally.

### 14.7 Room
Schema **v16** (AutoMigration 15 -> 16; v15 is group-app-2's `finds.shareWithGroup`): new table `group_kv(groupId, key, value BLOB)` and extra columns on `group_blobs` (`received`, `own`, `lastUsedMs`, `kind`); `group_kv` is in `GroupDataGuard.GROUP_TABLES`. group-app-2: chain 16 -> 17 for any further change. **CONFLICT NOTE (group-app-2):** v15 is already in the checkout (`finds.shareWithGroup`, `AutoMigration(14,15)`, `schemas/15.json`); group-core-2 could not be reached to coordinate, so group-core-2's `group_kv` / `group_blobs` changes must become **v16** (`AutoMigration(15,16)`).
Later versions (round 2): v17 `outing_archives` (5.1a), up to **v20** (`AutoMigration(19, 20)`, index-only: adds `index_group_finds_findUuid`, drops the redundant `index_group_finds_outingId` and the unused `index_group_events_groupId_type_hlcMs`). `docs/DATABASE.md` is the generated reference.

### 14.8 Signing cost (decision)
`SigningCostTest` (JVM/JCA): ECDSA P-256 sign 0.17 ms, verify 0.62 ms. Default rates (8 members, a fix every 10 s moving, presence every 5 s): 0.14 % of one core on the JVM, 0.62 % with a pessimistic Android estimate (Keystore TEE sign 10 ms, verify 1.5 ms), < 2 % even at 25 ms / 2 ms. A 10 000-event catch-up is ~15 s of verification on a mid phone, outside the lock (14.9). Decision: **per-event signatures stay**; the hash-chain option (D5) is not implemented; revisit only with a field measurement of the real Keystore sign latency.

### 14.9 Engine concurrency
Verification of a received `BATCH` runs outside the engine lock; storing runs in short lock sections (<= 32 envelopes), so UI calls are not blocked behind a large catch-up.

## 15. group-app-2 additions (requests to core, app side)
- Find visibility is three-level in the app (`FindVisibility` PRIVATE / GROUP / PUBLIC, Room v15 `finds.shareWithGroup` + `isPrivate`). The app maps PRIVATE to `FindSnapshot.isPrivate = true` (core already withdraws a shared find with a `FindDelete` when it becomes private).
- Requested core additions (default false, additive): `publishable: Boolean` on `FindSnapshot`, `FindMade`, `FindEdited` and `GroupFind` (true only for PUBLIC), so a friend's Group find is never offered to public destinations. **Done (group-c), see 15.1.**
- With `autoShareFinds` off, an explicit Group level on a not-yet-shared find should still publish it (explicit choice beats the automatic default). **Done (group-c), see 15.2.**

### 15.1 Per-find `publishable` flag (group-c)
- **Wire.** Envelope v3 (14.1). `Find` ends with a flags byte (bit 0 = publishable; the other bits are reserved, written 0 and ignored on read). `FindEdit` flag bit 8 says a `publishable` bool follows the photos; the engine always sets it on edits, so a level change (Group ↔ Public) is an ordinary `FindEdit`. The flag is inside the AES-GCM body and the version byte is in the header, both covered by the writer's ECDSA signature: a relay that holds the outing key can re-encrypt a changed body (AEAD alone would pass) or rewrite the header to v2, but the signature then fails and the envelope is dropped (`PublishableFlagTest`).
- **Fold.** `GroupFind.publishable` starts from the `Find` and takes every later `FindEdit` that carries the flag, in the owner's seq order (4.1). Finds of v2 peers are not publishable. Room keeps the flag without a schema change inside `group_finds.photoBlobsJson` (`{"publishable":true,"photos":[…]}`; a plain array, as written before, means not publishable). Decision (group-c round 2): it stays there, because the `group_*` tables live in the main `FieldTickDatabase` (core/data) and a column of its own needs a schema version of that database; it moves at the next schema change that touches `group_finds` anyway.
- **App mapping.** `GroupFeedSink.snapshot`: `isPrivate = visibility == PRIVATE`, `publishable = visibility == PUBLIC`. Private finds are never sent (a shared find that becomes Private is withdrawn with `FindDelete`).
- **Consent rule** (`ShareConsent.findAllowed`, `:feature:group`, the one rule every path uses): private destinations take every find this phone holds; a public destination takes a find only when the owner allows public sharing (profile capability, always true for me) **and** the find is publishable. My own finds follow their own visibility.
- **Paths that apply it.** (1) Session exports for Žhavá místa and every `publish = true` GPX/KML/GeoJSON (`GroupShare.export`); (2) a find kept from a friend (`GroupShare.findNotice`, by the friend's find uuid in the outing: card, GPX/KML share and the Žhavá místa link are blocked unless both flags hold; an unknown find, owner or outing blocks); (3) a trip file with rounded positions ("for wider sharing") is a public destination: with *Include the group's tracks and finds* members without consent lose their tracks and friends' finds need both flags (`GroupShare.tripForDestination`), and my own finds go in only when Shareable unless *Include private finds* is on (`TripExportJob`); exact-position trips stay a private destination (Group finds included, Private ones on request). Safecast is a read-only map source and an import format; the only Safecast-format export is the user's own drive log, so no friend data can reach it. (4) Leaderboard exports (*Share as CSV*, *Share as image*): the archive keeps both flags (`ArchivedFind.publishable`, `ArchivedMember.allowsPublicSharing`, JSON fields `p` / `pub`, false in archives written before), and `LeaderboardViewModel.exportable()` computes the boards with `ShareConsent.findAllowed` as the filter: a find that fails it still counts on the *Most finds* board, but never decides *Fair comparison* or *Hottest find* (no name, dose rate or position; a member left with none is "Finds not shareable"); the CSV and the card say how many finds were left out. On screen nothing changes. The share sheets of public session exports say "N friend finds left out (not marked as shareable)" next to the per-member lines (`GroupShareLines.leftOutFinds`). The outing archive itself (backup) and the MQTT/integration sink (own finds only) are not public find exports.

### 15.2 Explicit level and edits (group-c)
- `FindSnapshot.shareExplicitly` is true only when the user just chose the level (Records / find detail / live visibility button: `RecordsStore.setFindVisibility` → `GroupFindSync.changed(ids, visibilityChosen = true)`). `onFindEdited` shares a not yet shared find when the choice is explicit (Group or Public, even with `autoShareFinds` off), or automatically when `autoShareFinds` is on **and** the find was made during the outing (`tMs >= outing.startMs - 1 h`, slack for clock skew); renaming an old find during an outing no longer sends it.
- **Bulk changes ask first.** Choosing Group or Public for several finds at once in Records during an outing would send every one of them that is not shared yet, with exact positions. When the selection holds finds from before the outing (`FindSharing.madeDuringOuting` false, not shared with it yet: `GroupFindSync.findsFromBeforeOuting`), a dialog says "N finds from before this outing will be shared with the group, with exact positions" with *Cancel* / *Only new* / *Share*: *Only new* changes every level but passes only the outing's own finds as an explicit choice (`RecordsStore.setFindVisibility(ids, level, shareIds)`). A single find chosen on its own is shared as before.
- Edits and deletes reach the group from every place that changes a find: Records and the find detail (`FieldTickRecordsStore`: rename, note, photos, level, delete, delete with session), the survey engine (`FieldTickStore.deleteFind`), the map's "Undo" of a placed find (`MapViewModel`) and the discarded rock find (`LiveViewModel.discardRock`). A kept friend's find is never forwarded.
- **First send of a new find (group-final-fix, G-10/G-4).** A find marked during an outing is not sent the moment it is marked. `GroupFeedSink.onFind` holds its first send until the quick-capture panel for it closes or switches to another find (`QuickCaptureViewModel` → `QuickCapturePorts.panelClosed` → `GroupFeedSink.release`, after the typed name is saved), the user picks its level (`GroupFindSync.changed(visibilityChosen = true)` ends the hold: Group / Public share it at once through `onFindEdited`, Private never does), or `GroupFeedSink.FIRST_SEND_HOLD_MS` (10 s) pass, whichever comes first. A rename or a photo during the hold is not forwarded on its own (it would share the find before a Private choice): it goes out with the find when the hold ends. The row is read when the hold ends, so friends' notifications carry the name typed meanwhile, and a find made Private or undone in the window never reaches anyone. Car mode, the Quick Settings tile, the watch and a find placed on the map (`MapViewModel.createFind` → `GroupFeedSink.hold`) have no panel and get the plain 10 s hold. The hold lives in memory; a process death in the window is made up when the outing's session is linked again after the restart (`GroupRuntime.sendUnsentFinds`: every Group-level, non-kept find of the session made during the outing and older than the hold goes to `onFind`, which skips what was shared already and does nothing with automatic sharing off).
- **After the outing ended (group-c round 2).** Logs are per member and append-only, and every member keeps the key of an ended outing (a late joiner gets earlier outings only within its history window, 16.5), so nothing forbids it: `onFindEdited` / `onFindDeleted` write the `FindEdit` / `FindDelete` (Private = withdrawal) into **every** outing in which this phone shared the find and still holds the key (`outingsSharing`), active or ended, in any group it is still an active member of. Summaries list the control scope and the 47 newest outings, so the event reaches the others the next time they sync (next outing, or the Group screen's control sync). Limits: a group this phone left, or an outing older than the 47 newest, is not reached; a friend's kept copy stays theirs (R9); a stored outing archive is refreshed only by *Save results now* or the archive keeper.

### 15.3 Declined sweep proposals survive a restart (group-c)
`ProposalMemory` keeps, besides the declined/stopped plan ids, the details of the newest declined plans (`DeclinedRecord(plan, declinedAtMs)`, at most 10, each for 24 h), in `noBackupFilesDir/sweep_declined_proposals.bin` (`DeclinedProposalCodec`, written off the main thread, atomically). After a restart the "Declined proposals" list shows them with the original time; the one that is still the outing's latest plan can be accepted (normal flow, confirmation when a sweep runs), replaced ones are listed but cannot be accepted. Expired or surplus details are deleted; the plan ids stay, so an answered proposal is never asked again. Leaving or dissolving a group (`CoreGroupUiRepository.onGroupGone` → `PrefsProposalMemory.wipeDeclinedDetails`) deletes the file and tells a running tracker (`ProposalMemory.wiped` → `forgetDeclinedDetails`), so the group's plan polygons do not outlive it. The same happens when the group is dissolved elsewhere or I am removed (section 2.6). The declined list is reachable from the idle map whenever a declined proposal can still be accepted, and from the Group screen ("Declined sweep proposals (n)") while the outing runs.
- Observer without a detector: the app starts the existing location foreground service for an opt-in "Share my position" while in an outing and calls `GroupFeed.onFix`; no core change.
- The app consumes 14.2 and 14.3 through ports (`GroupPhotos`, `GroupPowerPort`) with fakes until group-core-2's code lands.

### Round 2 fix pass (app)
- **Working or past group:** the app takes `GroupSummary.active` (core) together with my own ACTIVE record; nothing else decides it.
- **Group settings name:** the field edits a local draft and writes each change through (it was bound to the stored value and lost letters). `GroupRuntime` publishes the profile only once the name has stayed unchanged for 1.5 s, so a friend's log does not keep every keystroke.
- **Join that finds nobody:** "Looking for your friend's phone…" has Cancel. After 60 s (`JoinViewModel.SLOW_AFTER_MS`) the screen says what to check while the search goes on: for a typed code "No phone with this code nearby. Check the code with your friend." with the note that a mistyped code never reaches the inviter (so it never counts as a wrong try), for a scanned invitation to stay close; with *Try again* (a fresh search with the same code or invitation) and *Edit code* / *Cancel*.
- **Member colours:** every screen, the map, coverage, Records and saved results show each member in `GroupPalette.assign` colour: members in a fixed order (organizer first, then by id) keep their chosen colour unless an earlier member has it, the others get the first free colour from a start derived from their id (dark-mode-safe colours first). The same roster gives the same colours on every phone; members who left or were removed keep theirs so nobody else's colour moves.
- **Leaderboard exports** apply each member's public-sharing consent as it is now (the roster), not the flag saved when the outing ended; a member the roster no longer lists keeps the saved flag. The screen says exports name a friend's find only when it is shareable and the friend allows public sharing now.
- **Split group (two outings at once):** the Group screen shows each other running outing ("Also running: …", started by, *Join this outing*); joining while on another outing asks "Switch to …?" (a phone takes part in one outing at a time, its track and finds stay with the first). Members are marked with the outing they are on (member list, Live strip, map callout) while two run; this is read from members' newest track points because the core does not expose an outing's participants (requested). "Outing started" offers go out for every running outing and say when joining leaves the current one.
- **Wording:** a member who left / was removed get different notifications; a pending delete after a dissolve says so; "Last synced" shows only while not in sync; the offline note says sync needs an outing or an open Group screen; default outing names are "Outing · 27 Dec, 14:05" (12/24-hour as the phone is set; no place name, which would need an online lookup); an approval request from someone with the name of a removed member shows a warning; group screen titles take two lines.


## 16. Several organizers, handover, history sharing (group-orgs)
Owner request: co-organizers "for when the organizer is not at the outing", a one-step handover, and Teams-like history sharing when someone is added. Every rule below is a pure function of the stored events, the same on every phone, and was written down before the code.

### 16.1 Roles and what an organizer may do
- Any number of members may be organizers (`Role.ORGANIZER`), at least one always. The creator is the first.
- **Any organizer** may: approve joins (any member still can too, D2 unchanged), remove members, rotate keys, dissolve the group, end a running outing for everyone (`OutingLeave` with reason "ended", written into the outing by an organizer, also one at home; every phone that has it ends the outing at that event's time), promote a member to organizer, demote an organizer (itself included: "step down"), hand over.
- **Handover** ("Make X organizer and step down") is two events in the organizer's own log, promote X then demote me; the demote's own past contains the promote, so the group is never without an organizer.
- **Leaving as an organizer** is allowed when another organizer exists; the last organizer can only dissolve or hand over first (core refuses with `LastOrganizerException`, the UI never offers it). A leave ends the organizer role; a member who comes back is a member.
- **Removing an organizer** first demotes it, then revokes it (two events, written together); a `Revoke` whose subject is an organizer in the revoke's own past is invalid. The app asks in its own words (owner decision): "Alex is an organizer. Remove them as organizer and from the group?" with *Remove* (error colour) / *Cancel*.

### 16.2 Authority events and their causal past
Authority events: `Role` (new type 26: subject, promote/demote), `Revoke`, `Dissolve` (membership subtype 1) and `KeyUpdate` (control and outing). From envelope v4 each carries **`seen`**: for every member, the highest seq up to which the writer held that member's control log without a gap (rejected, unreadable and `SeqSkip`-declared seqs count as held). That set of control events is the event's **past**; with the writer's own lower seqs.
- **Ready**: a phone evaluates an authority event only when it holds every seq of its past (members it does not know count as held). Until then the event is stored but has no effect (no purge, no key adopted, no role change).
- **Valid**: once ready, the event is valid iff its writer is an organizer in the role state computed from its past alone (below), the writer had not left before it (its own lower seqs), and, for a `Revoke`, the subject is not the writer and is not an organizer in that past. Validity depends only on the event's past, so a later arrival never flips it: purges, key deletions and dissolves never have to be undone.
- **Role state of a set of events**: start from the seed's organizers (the creator; a joiner's Welcome); take the role events and leaves of the set that are ready within the set (their own past is inside it) and valid, in order (hybrid time, writer id, seq); a promote adds its subject unless it is revoked in the set; a demote removes an organizer unless it is the last one; a leave removes its writer; revoked members are removed at the end. If nobody is left (only possible when the last organizers leave at the same moment apart from each other, or are removed concurrently), the **fallback** organizer is the member with the smallest id among the members of the set who are neither revoked nor left. *Owner decision (group-decisions): accepted. The fallback organizer has every organizer power, and rotates the control key away from the leavers like any organizer (`GroupDecisionsTest.whenTheLastOrganizersLeaveApartTheMemberWithTheSmallestIdBecomesOrganizer`).*
- **Current organizers** (UI, local decisions) = the role state of everything ready on this phone. It can change as events arrive; past validity cannot.
- **Written in the clear.** From v4 `Role`, `Revoke`, membership (leave, dissolve) and `SeqSkip` envelopes are kind 1 (signed, not encrypted), like key material: every member can read them under any key generation, so no phone ever waits for a key to complete an authority event's past. They hold roster facts every member sees anyway. A control envelope that is here but cannot be read yet (its generation's key is still to come) counts as held; `seen` counts only live rows at the writer (rejected rows are never relayed and could never be held elsewhere), with one exception (group-decisions): a control row the writer recorded as unreadable *here* (written under a key generation older than any it holds, `GroupRuntime.unreadableHere`, persisted in `group_kv` "unread") counts as held, because it is live on the phones that hold its key and is relayed from there. Without it a member admitted after a control rotation declared a past that stopped before the first older event; its own promotion lay outside it, so every phone, its own included, judged its demotions, removals and rotations invalid (`OrganizerAfterRotationTest`; `RandomSimTest`'s fifth stream, which failed 36 of 100 seeds without the fix). Cap and cutoff rejections still end the prefix. Rows recorded as unreadable before this build are not in the record (pre-release data only).
- **A removed member's events beyond its cutoff** go from the store and from memory and the roster is folded again (a phone that had applied a removed organizer's concurrent promotions before the removal arrived kept them in memory otherwise).
- Before writing an authority event a phone lifts its hybrid clock above every authority event it holds (as the leaver does, 2.4), so honest events are ordered after everything in their past even with clocks minutes apart; the order is only a tie-break for concurrent events.

### 16.3 Conflict rules (concurrent organizers, partitions)
| Concurrent events | Outcome, identical everywhere |
|---|---|
| A removes X while B promotes X | Both valid in their pasts; removal wins (a revoked member is never an organizer). |
| A demotes B while B demotes A | Both valid; in (hlc, writer, seq) order the first applies, the second would empty the set and is skipped: exactly one stays organizer. |
| An organizer demotes the last other organizer | Allowed (it remains); demoting the very last organizer (itself) is refused by the core and skipped in the fold. |
| B acts (removes, rekeys, dissolves) concurrently with its own demotion by A | B's event is valid (B was organizer in its past). B's events written after it learnt of its demotion are invalid (its past contains the demotion). A dishonest B can claim an older past (the same power an organizer always had; 2.7). |
| B acts concurrently with A demoting and removing B | Removal's cutoff of B's log applies to B's events as to anybody's: what B wrote beyond the cutoff is dropped where the removal is known (2.7: a phone that applied such an event first does not re-fetch what it purged). |
| A and B rekey concurrently | No collision: a key generation is `epoch << 16 | tag(writer)` with `tag` = the writer id's first two bytes, so two organizers produce two different generations of the next epoch. Members adopt every generation wrapped to them and write under the highest they hold; organizers grant the current epoch's generations to members without a wrap (2.4 rule 3, extended to the whole epoch). A wrap of either generation to someone who is gone triggers another rotation (`departedHoldsControlKey`, any organizer). Two organizers with the same tag (1 in 65 536) rekeying at the same moment apart would collide; accepted (2.7). |
| Two parts each rotated apart and advertise a generation the other does not know | While a member is missing, the advert takes turns with the older generations this phone holds (one turn in three, 37 s turns phased by member id), so the two parts recognise each other on a generation they share and exchange their key updates. |
| Two organizers rotate for the same departure while linked | Deduplicated: the organizer with the smallest id rotates at once, the n-th by id waits n × 20 s (engine time) and rotates only if the rotation is still needed. |
| Concurrent dissolve and anything | Dissolve wins (any valid dissolve). |
| Two outings started by two organizers apart | Unchanged (2.8, `ConcurrentOutingsTest`): two separate outings, each with its own id, key and participants. |

### 16.4 Rekey responsibility
Any organizer that sees a non-active member who may hold the current control key, or a running outing's key wrapped to someone gone, rotates (16.3 for deduplication). This also closes 2.7 "when the organizer leaves, nobody rotates": an organizer can leave only while another exists, and that one rotates.

### 16.5 History sharing when adding someone (backward secrecy)
The approver chooses what the new member can read: **Only from now on**, **last 1 / 7 / 30 days**, **last N days or outings** (custom), **Everything**. *Owner decision (group-decisions): only an organizer may choose; any other member who invites shares "from now on" (the approval card and the waiting invitation then say "New members see outings from now on", with the reason). Enforced in the protocol, not only in the UI (below): no honest phone grants beyond the effective window, and the new member ignores a member's history bundles and a member's grants of outings from before its window; the one gap is a modified inviter lying in its own joiner's Welcome (R1, 2.7).*
- The choice becomes an absolute time `historyFrom` on the approver's clock (now; now minus N days; the end of the N-th most recent ended outing; 0), written into the signed `Endorse` (v4 field). An outing is in the window when it ran at or after `historyFrom` (`endMs` missing or not before it). Outings running at the join are always shared ("from now on" includes the present; owner decision, kept): the Welcome carries their keys, and one running apart from the inviter is granted later (its first key, by an organizer; by the endorser too when the endorser is or was one) because it ended at or after the admission.
- **Only organizers reach back (group-decisions).** The approving core writes "from now on" for anybody who is not an organizer, whatever it is asked. The `Endorse` (v5) carries its writer's causal past (`seen`, as authority events do, and the writer lifts its clock above every authority event first), and every phone computes the effective window the same way (`historyFromOf`): the written `historyFrom` counts when the writer was an organizer in the endorsement's own past (the role state of 16.2; for the new member its own endorsement is judged by its Welcome's seed, which reflects the inviter's view, R1); otherwise, and while that past is not all here, the window starts at `max(historyFrom, endorsement hlc - 65 min)`, never earlier than "now" give or take the approver's clock lifts (up to 1 h for the joiner's clock, 5 min skew), so an honest "from now on" is never narrowed and a running outing is never cut off. The judgement depends only on the endorsement's past, so it never flips: a window written by an organizer that was being demoted concurrently stands (16.3). Enforcement points: (1) every phone's automatic grants of ended outings' first keys use the effective window; (2) the new member opens `HistoryGrant` bundles only when its admitting endorsement was written by an organizer (and then drops entries that ended before its window), and keeps bundles waiting while its endorsement is not judged yet (re-read at start-up); (3) a grant of an outing the subject holds no key of that started (by its `OutingStart`'s signed header time) before the subject's window counts only when its writer is or was an organizer (`organizerChain`; decided when the key would be adopted): a member's grant of such an outing counts for nothing, so an outing that ran apart from a non-organizer inviter reaches the new member through an organizer's grant (organizers check the window themselves), while a member's grant of an outing started after the join still counts (2.4 rule 3); (4) a Welcome from a member is not refused, its window is just narrowed. Limit (2.7): the new member judges its inviter by the Welcome (R1). A member who is demoted while the approval prompt is shown shares "from now on" (the core checks the role at the tap).
- Keys: the Welcome carries the control key and the running outings' keys as before; after the joiner's acknowledgement the approver writes `HistoryGrant` events (type 27, key material, control log): one sealed bundle per event (ECDH to the joiner, AES-GCM), each entry an ended outing in the window with its metadata (id, name, start, end, starter) and **every key generation** of it. The joiner checks each outing id against its generation-0 key check (4.3) and registers it as ended. Nobody else's automatic grant goes beyond the window: the gen-0 grant of an ended outing (2.8) now requires `endMs >= historyFrom` of the subject's admitting endorsement (it used to compare with the admission time only).
- Not decryptable outside the window: past outings' content is under per-outing keys the joiner never receives; sync offers a scope only when the receiver lists it in its summary, which lists only scopes it holds a key for, so out-of-window outing data is never sent to it; blob chunks are answered only for outings the requester listed; the sync status counts only outings it holds (no "incomplete" for others). Summaries list the running outings, the 24 newest and a rotating window over the rest, so a member given more than 47 outings syncs all of them over time.
- Metadata exposure (group-decisions): from envelope v5 an outing's name and start are sealed under its own key (4.3), so the control key no longer reads them. What remains visible to a member without the outing's key is listed in 2.1 (existence, starter and approximate time from the signed header, who received its first key, further key generations, sizes); the roster history stays readable to every member (decision 5, 2.1).
- Leaderboards and Records on the new member's phone are built from what it holds, so they cover exactly the shared outings.
- Limits: anybody who already holds old data can re-share it (trip file, screenshots); history sharing controls keys, not people. Only organizers share history from before the admission (above); an organizer can share up to everything it holds.

### 16.6 Wire version (group-orgs)
Envelope v4 (`seen` on authority events, `Role` and `HistoryGrant` types, `historyFrom` in `Endorse`, generation numbers above 2^20); link HELLO v3; invite payload v2; join request with the joiner's clock and join-protocol version 2; Welcome with its own version byte, the inviter's `seen` and the acknowledgement. Older builds fail cleanly: they cannot parse the QR ("not an invitation"), a typed-code join is refused with `ERR_VERSION` (shown as "update the app"), and links between builds are refused at the hello ("protocol version" in the link log), so nothing half-syncs with a roster folded by other rules. This build still reads its own stored v2/v3 envelopes.

**group-decisions (v5).** Envelope v5 (sealed outing metadata and the new outing id form in `OutingStart`, `seen` in `Endorse`, `Endorse` written in the clear), link HELLO v4, join-protocol version 3. The inviter now also sends its join-protocol version in the sealed challenge, and both sides require the same version (an inviter used to accept any request at or above its own): a joiner of another build stops at the challenge, before the inviter is asked to approve anybody, and both directions end with `JoinFailure.VERSION`, shown as "This phone and your friend's phone run different FieldTick versions. Update both and try again." (it used to be "unknown error"). An older joiner reads no version in the challenge and is refused at its request (`ERR_VERSION`, which older builds show as their own message). The invite payload stays v2, so an older build's QR still reaches the challenge and gets the version message instead of "not an invitation". Stored v2 to v4 envelopes still load (v4 `OutingStart` with its name in the clear and the old id; `CodecTest`, `GroupDecisionsTest.anOutingStartedInAnOlderV4LogStillLoads`, the mixed-version simulation).
