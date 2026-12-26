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

## Data sent to the FlipForge server

To calculate suggestions, the plugin sends the following to the FlipForge server:

- your Grand Exchange offers (item, price, quantity, state), available coins and GE slots
- your plugin settings (budget, risk level, pricing mode)
- your character name (used to bind your key to one character)
- your IP address (as with any internet request)

No passwords or account credentials are collected.

## License

BSD 2-Clause, see [LICENSE](LICENSE).
