// Loading all tests blocks the browser for some seconds. It must not count as lost, because the tests would start once more.
config.set({
    pingTimeout: 60000,
    browserDisconnectTimeout: 30000,
    browserNoActivityTimeout: 120000,
    client: {
        ...config.client,
        mocha: { ...(config.client || {}).mocha, timeout: 10000 },
    },
});
