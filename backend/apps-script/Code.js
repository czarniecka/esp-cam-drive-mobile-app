const DRIVE = 'https://www.googleapis.com';

function setupProject() {
  const props = PropertiesService.getScriptProperties();
  if (props.getProperty('FOLDER_ID')) return;
  const folder = drivePost_('/drive/v3/files?fields=id', {
    name: 'ESPCam projekt',
    mimeType: 'application/vnd.google-apps.folder',
  });
  props.setProperty('FOLDER_ID', JSON.parse(folder.getContentText()).id);
}

function doPost(e) {
  try {
    const body = JSON.parse(e.postData.contents);
    const props = PropertiesService.getScriptProperties();
    const uploader = uploaderForKey_(props, body.key);
    if (!uploader) return json_({ error: 'unauthorized' });
    if (!Number.isSafeInteger(body.size) || body.size < 1 ||
        typeof body.name !== 'string' || !/^[^/\\\x00-\x1F\x7F]{1,240}\.mp4$/i.test(body.name)) {
      return json_({ error: 'invalid_recording' });
    }
    const folder = props.getProperty('FOLDER_ID');
    if (!folder) return json_({ error: 'project_not_configured' });
    const response = drivePost_('/upload/drive/v3/files?uploadType=resumable&fields=id,size,parents,ownedByMe', {
      name: uploader === 'pilot' ? body.name : uploader + '_' + body.name,
      appProperties: { uploader },
      parents: [folder],
      mimeType: 'video/mp4',
    }, {
      'X-Upload-Content-Type': 'video/mp4',
      'X-Upload-Content-Length': String(body.size),
    });
    const headers = response.getAllHeaders();
    const location = Object.keys(headers).find(name => name.toLowerCase() === 'location');
    if (!location || typeof headers[location] !== 'string') {
      return json_({ error: 'missing_upload_session' });
    }
    return json_({ uploadUrl: headers[location] });
  } catch (_) {
    return json_({ error: 'session_request_failed' });
  }
}

function drivePost_(path, body, headers = {}) {
  return UrlFetchApp.fetch(DRIVE + path, {
    method: 'post',
    contentType: 'application/json',
    headers: { ...headers, Authorization: 'Bearer ' + ScriptApp.getOAuthToken() },
    payload: JSON.stringify(body),
    followRedirects: false,
  });
}

function json_(body) {
  return ContentService.createTextOutput(JSON.stringify(body))
    .setMimeType(ContentService.MimeType.JSON);
}

function uploaderForKey_(props, key) {
  if (typeof key !== 'string' || !key) return null;
  const slots = [
    ['PILOT_KEY_1', 'osoba1'],
    ['PILOT_KEY_2', 'osoba2'],
    ['PILOT_KEY_3', 'osoba3'],
    ['PILOT_KEY', 'pilot'],
  ];
  const matches = slots.filter(([property]) => props.getProperty(property) === key);
  return matches.length === 1 ? matches[0][1] : null;
}

