// Tests that click through several dialogs take longer than the two seconds of Mocha when other builds are running.
config.set({ client: { mocha: { timeout: 20000 } } });
