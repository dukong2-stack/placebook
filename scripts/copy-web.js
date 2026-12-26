// 저장소 맨 위의 웹앱 파일을 www/placebook/ 으로 복사 (앱 안 주소: https://dukong2-stack.github.io/placebook/index.html)
const fs = require('fs'), path = require('path');
const root = path.join(__dirname, '..'), out = path.join(root, 'www', 'placebook');
fs.rmSync(path.join(root, 'www'), { recursive: true, force: true });
fs.mkdirSync(out, { recursive: true });
const files = fs.readdirSync(root).filter(f => /\.(html|webmanifest|png|js|json|svg|css|woff2)$/.test(f) && !['package.json', 'package-lock.json', 'capacitor.config.json'].includes(f));
for (const f of files) fs.copyFileSync(path.join(root, f), path.join(out, f));
fs.writeFileSync(path.join(root, 'www', 'index.html'), '<!doctype html><meta charset="utf-8"><script>location.replace("/placebook/index.html")</script>');
console.log('웹 파일 ' + files.length + '개 복사:', files.join(', '));
