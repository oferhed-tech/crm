'use strict';
const retry = () => window.CRMDesktop && window.CRMDesktop.retry();
document.getElementById('retry').addEventListener('click', retry);
setTimeout(retry, 20000);
