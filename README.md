# FlipForge

Grand Exchange flipping suggestions for Old School RuneScape, inside RuneLite.

FlipForge suggests what to buy and sell, at which price and in what quantity, and helps you set up
offers in the Grand Exchange: it highlights the buttons to click and fills in the suggested value
when you press **E**. It also tells you when an active offer should be modified or cancelled.

- Main game and Hardcore (tax-free) price markets
- Free-to-play filtering on F2P worlds
- Profit tracking per session and flip history

## How it works

Suggestions are calculated on the FlipForge server from public
[OSRS Wiki real-time prices](https://prices.runescape.wiki/). The pricing engine is not part of this
repository.

## Getting started

The server connection is **off by default**. To get suggestions, open the RuneLite settings, find
FlipForge and enable **Use FlipForge server**. Then open the FlipForge side panel and visit the
Grand Exchange.

## Data sent to the FlipForge server

Nothing is sent until you enable **Use FlipForge server**. Once enabled, to calculate suggestions, the plugin sends the following to the FlipForge server:

- your Grand Exchange offers (item, price, quantity, state), available coins, GE slots and the items
  you hold for flipping
- the outcome of your finished offers (item, buy or sell, quantity, how much filled and how long it took),
  stored without any user identifier, so suggestions learn which items really fill
- your plugin settings (budget, risk level, minimum profit, how often you adjust offers)
- a random, anonymous install ID created by the plugin (used to share suggestions fairly between users,
  for rate limiting and to back up your flip log)
- your IP address (as with any internet request)

Your character name is **not** sent. No account, key or sign-up is needed.

No passwords or account credentials are collected.

## Support

Questions, bug reports and feedback: [FlipForge Discord](https://discord.gg/nBCfK55nww)

## License

BSD 2-Clause, see [LICENSE](LICENSE).
