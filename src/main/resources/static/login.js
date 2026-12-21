const message = document.querySelector('#message');
if (new URLSearchParams(location.search).has('error')) message.textContent = 'Check your username and password.';
fetch('/api/v1/csrf').then(response => response.json()).then(data => {
    const field = document.querySelector('#csrf');
    field.name = data.csrfParameter;
    field.value = data.csrfToken;
    document.querySelector('button').disabled = false;
}).catch(() => message.textContent = 'Could not connect. Reload to try again.');
