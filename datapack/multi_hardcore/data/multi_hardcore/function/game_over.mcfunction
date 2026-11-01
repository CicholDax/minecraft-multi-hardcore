# @s = 最初に死亡したプレイヤー
scoreboard players set #over hc.state 1
tellraw @a [{selector:"@s",color:"red",bold:true},{text:" が死亡しました。このワールドは終了です。",color:"red"}]
title @a times 10 100 40
title @a subtitle [{selector:"@s",color:"gray"},{text:" が死亡しました",color:"gray"}]
title @a title {text:"GAME OVER",color:"dark_red",bold:true}
execute as @a at @s run playsound minecraft:entity.wither.death master @s ~ ~ ~ 1 1
