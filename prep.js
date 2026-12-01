// копирует библиотеки чтения документов в assets, чтобы приложение работало без интернета
const fs = require("fs");
const d = "app/src/main/assets/www/lib";
fs.mkdirSync(d, { recursive: true });
const cp = (a, b) => fs.copyFileSync(a, d + "/" + b);
cp("node_modules/jszip/dist/jszip.min.js", "jszip.min.js");
cp("node_modules/mammoth/mammoth.browser.min.js", "mammoth.browser.min.js");
cp("node_modules/pdfjs-dist/build/pdf.min.js", "pdf.min.js");
cp("node_modules/pdfjs-dist/build/pdf.worker.min.js", "pdf.worker.min.js");
console.log("libs copied");
