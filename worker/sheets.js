/**
 * Sheets regeneration seam (v0.5 M4, §4.4).
 *
 * The Events tab is the truth; the Missions and Potential tabs are
 * derived read-models the Worker regenerates from Events. This
 * module implements that regeneration against the Google Sheets API
 * using a service-account JWT signed with WebCrypto (RS256) — no
 * external dependencies, Cloudflare Workers runtime APIs only.
 *
 * ACTIVATION: this seam runs only when the GOOGLE_SERVICE_ACCOUNT_JSON
 * secret exists (wrangler secret put GOOGLE_SERVICE_ACCOUNT_JSON).
 * Until then regenerateSheet() returns {skipped:true} and the Sheet
 * mirror is maintained by Anton's side (the google_sheets connector)
 * while the Worker remains the live sync plane. No Google credential
 * ever lives in the app.
 *
 * The service account needs Editor access to the workbook
 * "Missions — Anton Reminders" (id YOUR_SPREADSHEET_ID).
 * The workbook id is passed in via the SPREADSHEET_ID secret so the
 * code carries no hard-coded ids.
 *
 * Flow: build JWT -> exchange for an access token at
 * oauth2.googleapis.com/token -> PUT values for Missions!A1:F and
 * Potential!A1:H (RAW; the tabs are fully rewritten from the replayed
 * read-model, so a failed regeneration leaves the previous tabs in
 * place — the caller only writes after a successful read-model build).
 * NOTE: the read-model is passed in by worker.js's replay(); this
 * module takes the two row arrays and writes them. Direct sheet edits
 * are detected by Anton's side on the next sync (row hash/revision
 * mismatch) and synthesised into `updated` events — that synthesis
 * lives Anton-side until a later milestone wires it into the Worker.
 */

function base64url(bytes) {
  let bin = '';
  for (let i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
  return btoa(bin).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

function base64urlText(text) {
  return base64url(new TextEncoder().encode(text));
}

async function accessToken(serviceAccount) {
  const now = Math.floor(Date.now() / 1000);
  const header = base64urlText(JSON.stringify({ alg: 'RS256', typ: 'JWT' }));
  const claim = base64urlText(
    JSON.stringify({
      iss: serviceAccount.client_email,
      scope: 'https://www.googleapis.com/auth/spreadsheets',
      aud: 'https://oauth2.googleapis.com/token',
      exp: now + 3600,
      iat: now,
    }),
  );
  const unsigned = header + '.' + claim;
  // The private key arrives PEM-encoded; strip headers and base64-decode.
  const pem = serviceAccount.private_key
    .replace(/-----BEGIN PRIVATE KEY-----/g, '')
    .replace(/-----END PRIVATE KEY-----/g, '')
    .replace(/\s/g, '');
  const der = Uint8Array.from(atob(pem), (c) => c.charCodeAt(0));
  const key = await crypto.subtle.importKey(
    'pkcs8',
    der.buffer,
    { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' },
    false,
    ['sign'],
  );
  const sig = await crypto.subtle.sign(
    'RSASSA-PKCS1-v1_5',
    key,
    new TextEncoder().encode(unsigned),
  );
  const jwt = unsigned + '.' + base64url(new Uint8Array(sig));
  const resp = await fetch('https://oauth2.googleapis.com/token', {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body:
      'grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer'
      + '&assertion=' + encodeURIComponent(jwt),
  });
  if (!resp.ok) {
    throw new Error('token exchange failed: HTTP ' + resp.status);
  }
  const data = await resp.json();
  return data.access_token;
}

async function writeRange(spreadsheetId, token, range, values) {
  const url =
    'https://sheets.googleapis.com/v4/spreadsheets/' + spreadsheetId
    + '/values/' + encodeURIComponent(range)
    + '?valueInputOption=RAW';
  const resp = await fetch(url, {
    method: 'PUT',
    headers: {
      Authorization: 'Bearer ' + token,
      'Content-Type': 'application/json',
    },
    body: JSON.stringify({ range, majorDimension: 'ROWS', values }),
  });
  if (!resp.ok) {
    const text = await resp.text();
    throw new Error('Sheets write failed (' + range + '): HTTP ' + resp.status + ' ' + text);
  }
  return resp.json();
}

/**
 * Regenerate both derived tabs from a replayed read-model.
 * `readModel` is { missions: [...], potentials: [...] } as built by
 * worker.js's replay(). Returns {ok, skipped, reason} — never throws
 * to the caller; failures are reported as {ok:false, error}.
 */
export async function regenerateSheet(env, readModel) {
  if (!env.GOOGLE_SERVICE_ACCOUNT_JSON) {
    return {
      ok: true,
      skipped: true,
      reason:
        'no GOOGLE_SERVICE_ACCOUNT_JSON secret — Sheet mirror stays with Anton (connector); Worker is the live sync plane',
    };
  }
  if (!env.SPREADSHEET_ID) {
    return { ok: false, skipped: false, error: 'SPREADSHEET_ID secret not set' };
  }
  try {
    const serviceAccount = JSON.parse(env.GOOGLE_SERVICE_ACCOUNT_JSON);
    const token = await accessToken(serviceAccount);
    const missions = readModel ? readModel.missions || [] : [];
    const potentials = readModel ? readModel.potentials || [] : [];
    const missionRows = [
      ['mission_id', 'title', 'due_time', 'status', 'list', 'notes'],
      ...missions.map((m) => [
        m.mission_id,
        m.title,
        m.due ? new Date(m.due).toISOString() : '',
        m.status,
        m.list,
        m.notes,
      ]),
    ];
    const potentialRows = [
      ['potential_id', 'title', 'details', 'list', 'due', 'source', 'source_ref', 'status'],
      ...potentials.map((p) => [
        p.potential_id,
        p.title,
        p.details,
        p.list,
        p.due ? new Date(p.due).toISOString().slice(0, 10) : '',
        p.source,
        p.source_ref,
        p.state,
      ]),
    ];
    await writeRange(env.SPREADSHEET_ID, token, 'Missions!A1:F', missionRows);
    await writeRange(env.SPREADSHEET_ID, token, 'Potential!A1:H', potentialRows);
    return {
      ok: true,
      skipped: false,
      missions: missions.length,
      potentials: potentials.length,
    };
  } catch (err) {
    return { ok: false, skipped: false, error: String(err) };
  }
}
