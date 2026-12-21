const {execFileSync} = require('node:child_process');
const {join} = require('node:path');
const {readdirSync} = require('node:fs');

function snapshot(id) {
    const dir = join(__dirname, '../target/dependency');
    const driver = process.env.RPM_JDBC_JAR || join(dir, readdirSync(dir).find(f => /^postgresql-.*\.jar$/.test(f)));
    return execFileSync('java',['-cp',driver,join(__dirname,'Snapshot.java'),id],
        {encoding:'utf8',maxBuffer:32*1024*1024}).trim().split('\n').filter(Boolean).map(line => JSON.parse(line));
}

function match(item,row) {
    return !!item && Object.keys(row).every(key =>
        (key === 'generatedAt' ? Date.parse(item[key]) : item[key]) === row[key]);
}

module.exports = {snapshot,match};
