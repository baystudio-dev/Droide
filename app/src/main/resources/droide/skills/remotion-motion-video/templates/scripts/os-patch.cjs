// Android blocks uv_interface_addresses(), which makes Node's os.networkInterfaces()
// throw EACCES. Remotion only uses it to pick a local bind host, so expose loopback.
const os = require('os');

try {
  os.networkInterfaces();
} catch {
  os.networkInterfaces = () => ({
    lo: [
      {
        address: '127.0.0.1',
        netmask: '255.0.0.0',
        family: 'IPv4',
        mac: '00:00:00:00:00:00',
        internal: true,
        cidr: '127.0.0.1/8',
      },
    ],
  });
}
