package chronus.network;

import chronus.players.PlayerNames;

/**
 * What every player's connection shares, besides the settings: the server names of the players
 * and the staff logins. One of each per Chronus.
 */
record Services(PlayerNames names, Staff staff) {
}
