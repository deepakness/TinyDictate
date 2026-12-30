#!/usr/bin/env node
// Checks that the repository is ready to be released as <tag>, then prints that version's notes.
//
//   node scripts/check-release.js v1.3.0 [app.json of the previous release]
const fs = require('node:fs');
const path = require('node:path');

const [tag, previousPath] = process.argv.slice(2);
const root = path.join(__dirname, '..');
const readJson = (file) => JSON.parse(fs.readFileSync(file, 'utf8'));
const fail = (message) => {
  console.error(process.env.GITHUB_ACTIONS ? `::error::${message}` : `ERROR: ${message}`);
  process.exit(1);
};

if (!/^v\d+\.\d+\.\d+$/.test(tag ?? '')) fail(`The tag must look like v1.2.3, not "${tag ?? ''}".`);
const version = tag.slice(1);

const { expo } = readJson(path.join(root, 'app.json'));
if (expo.version !== version) fail(`The tag is ${tag} but app.json says ${expo.version}.`);
const packageVersion = readJson(path.join(root, 'package.json')).version;
if (packageVersion !== version) fail(`The tag is ${tag} but package.json says ${packageVersion}.`);

if (previousPath) {
  const previous = readJson(previousPath).expo.android.versionCode;
  const current = expo.android.versionCode;
  if (!(current > previous)) {
    fail(`Raise versionCode in app.json: it is ${current}, and the last release used ${previous}.`);
  }
}

const sections = fs.readFileSync(path.join(root, 'CHANGELOG.md'), 'utf8').split(/^## /m).slice(1);
const section = sections.find((s) => s.split('\n', 1)[0].trim() === version);
const notes = section?.slice(section.indexOf('\n')).trim();
if (!notes) fail(`CHANGELOG.md has no notes under "## ${version}".`);
console.log(notes);
